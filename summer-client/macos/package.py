"""Build a local macOS distribution using the architecture of the installed Rust toolchain."""
import os
import hashlib
import json
from pathlib import Path
import plistlib
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

client = Path(__file__).resolve().parents[1]
repo = client.parent
output = repo / "build" / "summer-client"


def run(*args):
    subprocess.run(args, cwd=client, check=True)


def build_binary(directory, name):
    # Use the client's toolchain and build target for both executables.
    result = subprocess.check_output(
        ["cargo", "build", "--release", "--locked", "--manifest-path",
         directory / "Cargo.toml", "--message-format=json-render-diagnostics"],
        cwd=client, text=True,
    )
    for line in result.splitlines():
        artifact = json.loads(line)
        if artifact.get("executable") and artifact["target"]["name"] == name:
            return Path(artifact["executable"])
    raise RuntimeError(f"Cargo did not produce {name}")


def package():
    cli = build_binary(client, "summer-client")
    arch = subprocess.check_output(["lipo", "-archs", cli], text=True).strip()
    version = subprocess.check_output([cli, "--version"], text=True).strip().split()[-1]
    if arch not in {"x86_64", "arm64"} or not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise ValueError("unsupported executable")
    output.mkdir(parents=True, exist_ok=True)
    name = f"summer-client-{version}-macos-{arch}"
    zip_path = output / (name + ".zip")
    checksum = zip_path.with_suffix(".zip.sha256")
    if zip_path.exists() or checksum.exists():
        raise FileExistsError("Preserve the existing distribution or use a new version.")
    source = repo.parent / "rathole"
    engine = os.environ.get("SUMMER_RATHOLE_BINARY")
    if not engine and not (source / "Cargo.toml").is_file():
        raise FileNotFoundError("Check out ../rathole or set SUMMER_RATHOLE_BINARY and SUMMER_RATHOLE_LICENSE.")
    engine = Path(engine).resolve(strict=True) if engine else build_binary(source, "rathole")
    license_text = Path(os.environ.get("SUMMER_RATHOLE_LICENSE", source / "LICENSE"))
    if arch not in subprocess.check_output(["lipo", "-archs", engine], text=True).split():
        raise ValueError("incompatible rathole architecture")
    with tempfile.TemporaryDirectory(dir=output) as directory:
        stage = Path(directory)
        folder = stage / name
        app = folder / "Summer Client.app"
        mac = app / "Contents/MacOS"
        mac.mkdir(parents=True)
        shutil.copy2(cli, mac / "summer-client")
        run("strip", "-x", mac / "summer-client")
        run("swiftc", "-O", "-target", arch + "-apple-macosx13.0", *sorted((client / "macos").glob("*.swift")), "-o", mac / "SummerClient")
        info = dict(CFBundleExecutable="SummerClient", CFBundleIdentifier="com.abluepoint.summer-client",
                    CFBundleName="Summer Client", CFBundleVersion=version, CFBundleShortVersionString=version,
                    CFBundlePackageType="APPL", LSUIElement=True, LSMinimumSystemVersion="13.0",
                    NSHumanReadableCopyright="Summer Client")
        (app / "Contents/Info.plist").write_bytes(plistlib.dumps(info))
        shutil.copy2(license_text, folder / "rathole-LICENSE")
        shutil.copy2(engine, mac / "rathole")
        for item in (mac / "rathole", mac / "summer-client", app):
            run("codesign", "--force", "--sign", "-", item)
        run("codesign", "--verify", "--strict", "--deep", app)
        version_info = subprocess.check_output([mac / "rathole", "--version"], text=True)
        if not re.search(r"^cargo Features:.*\bp2p\b", version_info, re.M):
            raise ValueError("the bundled rathole must include the p2p feature")
        run(mac / "SummerClient", "--check-menu")
        run(mac / "summer-client", "device")
        help_text = subprocess.check_output([mac / "summer-client", "--help"], text=True, env={"PATH": ""})
        if re.search(r"^  agent\s", help_text, re.M) or "  runtime " not in help_text or "  network " not in help_text or b"python3" in (mac / "summer-client").read_bytes():
            raise RuntimeError("unexpected legacy runtime in client")
        shutil.copy2(client / "README.md", folder / "README.md")
        archive = stage / zip_path.name
        run("ditto", "-c", "-k", "--norsrc", "--keepParent", folder, archive)
        with ZipFile(archive) as zipped:
            bundled = zipped.getinfo((mac / "rathole").relative_to(stage).as_posix())
            if not ((bundled.external_attr >> 16) & 0o111) or zipped.read(bundled) != (mac / "rathole").read_bytes():
                raise RuntimeError("invalid bundled rathole")
            if zipped.testzip() is not None or any("__pycache__" in n or ".DS_Store" in n or n.endswith((".py", ".pyc", ".zip")) for n in zipped.namelist()):
                raise RuntimeError("invalid archive")
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        archive.rename(zip_path)
        checksum.write_text(f"{digest}  {zip_path.name}\n", encoding="utf-8")
        print(zip_path)


if __name__ == "__main__":
    package()
