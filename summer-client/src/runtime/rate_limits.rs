//! Project only quota fields on the execution host. Account IDs, reset tokens,
//! transcript statistics and provider diagnostics stay on this machine.
use serde_json::{json, Value};

fn bucket(row: &Value) -> Value {
    let window = |v: &Value| {
        v["usedPercent"].as_f64().map(|used| {
            json!({"usedPercent":used,"windowDurationMins":v["windowDurationMins"].as_u64(),
                "resetsAt":v["resetsAt"].as_u64()})
        })
    };
    let credits = &row["credits"];
    json!({
        "limitId":row["limitId"].as_str(), "limitName":row["limitName"].as_str(),
        "planType":row["planType"].as_str(),
        "primary":window(&row["primary"]), "secondary":window(&row["secondary"]),
        "credits":credits.is_object().then(|| json!({
            "unlimited":credits["unlimited"].as_bool(), "balance":credits["balance"].as_str()
        }))
    })
}

pub(super) fn codex(result: &Value) -> Value {
    let mut groups = serde_json::Map::new();
    if let Some(rows) = result["rateLimitsByLimitId"].as_object() {
        for (key, row) in rows.iter().filter(|(k, _)| k.len() <= 128).take(64) {
            groups.insert(key.clone(), bucket(row));
        }
    }
    json!({
        "rateLimits":bucket(&result["rateLimits"]), "rateLimitsByLimitId":groups,
        "rateLimitResetCredits":{"availableCount":result["rateLimitResetCredits"]["availableCount"].as_u64()}
    })
}

pub(super) fn claude(usage: &Value) -> Value {
    let mut windows = Vec::new();
    let limits = &usage["rate_limits"];
    if usage["rate_limits_available"] != false {
        // get_usage reports percentages (0–100), unlike rate_limit_event fractions.
        let mut push = |v: &Value, mins: u32, name: Option<&str>| {
            if let Some(used) = v["utilization"].as_f64() {
                windows.push(
                    json!({"name":name,"usedPercent":used,"windowDurationMins":mins,
                    "resetsAt":v["resets_at"].as_str()}),
                );
            }
        };
        push(&limits["five_hour"], 300, None);
        push(&limits["seven_day"], 10080, None);
        for (key, name) in [
            ("seven_day_opus", "Opus"),
            ("seven_day_sonnet", "Sonnet"),
            ("seven_day_oauth_apps", "OAuth Apps"),
        ] {
            push(&limits[key], 10080, Some(name));
        }
        if let Some(rows) = limits["model_scoped"].as_array() {
            for row in rows.iter().take(32) {
                if let Some(name) = row["display_name"]
                    .as_str()
                    .filter(|s| !s.is_empty() && s.len() <= 128)
                {
                    push(row, 10080, Some(name));
                }
            }
        }
    }
    json!({"planType":usage["subscription_type"].as_str(),"windows":windows})
}
