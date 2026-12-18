"""Build a local macOS distribution using the architecture of the installed Rust toolchain."""
import os
import hashlib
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


def package():
    run("cargo", "build", "--release", "--locked")
    cli = client / "target/release/summer-client"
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
    with tempfile.TemporaryDirectory(dir=output) as directory:
        stage = Path(directory)
        folder = stage / name
        app = folder / "Summer Client.app"
        mac = app / "Contents/MacOS"
        mac.mkdir(parents=True)
        shutil.copy2(cli, mac / "summer-client")
        run("strip", "-x", mac / "summer-client")
        run("swiftc", "-O", "-target", arch + "-apple-macosx13.0", client / "macos/Account.swift", client / "macos/Connections.swift", client / "macos/main.swift", "-o", mac / "SummerClient")
        info = dict(CFBundleExecutable="SummerClient", CFBundleIdentifier="com.abluepoint.summer-client",
                    CFBundleName="Summer Client", CFBundleVersion=version, CFBundleShortVersionString=version,
                    CFBundlePackageType="APPL", LSUIElement=True, LSMinimumSystemVersion="13.0",
                    NSHumanReadableCopyright="Summer Client")
        (app / "Contents/Info.plist").write_bytes(plistlib.dumps(info))
        engine = os.environ.get("SUMMER_RATHOLE_BINARY")
        if engine:
            if arch not in subprocess.check_output(["lipo", "-archs", engine], text=True).split():
                raise ValueError("incompatible rathole architecture")
            license_text = Path(os.environ.get("SUMMER_RATHOLE_LICENSE", repo.parent / "rathole/LICENSE"))
            shutil.copy2(license_text, folder / "rathole-LICENSE")
            shutil.copy2(engine, mac / "rathole")
            run("codesign", "--force", "--sign", "-", mac / "rathole")
        for item in (mac / "summer-client", app):
            run("codesign", "--force", "--sign", "-", item)
        run("codesign", "--verify", "--strict", "--deep", app)
        run(mac / "SummerClient", "--check-menu")
        run(mac / "summer-client", "device")
        help_text = subprocess.check_output([mac / "summer-client", "--help"], text=True, env={"PATH": ""})
        if re.search(r"^  agent\s", help_text, re.M) or "  runtime " not in help_text or "  network " not in help_text or b"python3" in (mac / "summer-client").read_bytes():
            raise RuntimeError("unexpected legacy runtime in client")
        shutil.copy2(client / "README.md", folder / "README.md")
        archive = stage / zip_path.name
        run("ditto", "-c", "-k", "--norsrc", "--keepParent", folder, archive)
        with ZipFile(archive) as zipped:
            if zipped.testzip() is not None or any("__pycache__" in n or ".DS_Store" in n or n.endswith((".py", ".pyc", ".zip")) for n in zipped.namelist()):
                raise RuntimeError("invalid archive")
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        archive.rename(zip_path)
        checksum.write_text(f"{digest}  {zip_path.name}\n", encoding="utf-8")
        print(zip_path)


if __name__ == "__main__":
    package()
