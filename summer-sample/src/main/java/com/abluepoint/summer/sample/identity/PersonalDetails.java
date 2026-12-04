package com.abluepoint.summer.sample.identity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
@JsonIgnoreProperties({"gender", "birthday"})
record PersonalDetails(
        @Column(name = "profile_nickname", length = 200) String nickname,
        @Column(name = "profile_region", length = 200) String region,
        @Column(name = "profile_location", length = 200) String location,
        @Column(name = "profile_address", length = 200) String address,
        @Column(name = "profile_bio", length = 200) String bio) {

    PersonalDetails {
        nickname = clean(nickname);
        region = clean(region);
        location = clean(location);
        address = clean(address);
        bio = clean(bio);
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
