import json
import os
import re
from datetime import datetime, timezone

GRADLE_FILE = os.path.join("android", "app", "build.gradle")
OUTPUT_FILE = "version.json"


def main() -> None:
    with open(GRADLE_FILE, "r", encoding="utf-8") as f:
        content = f.read()

    ver_match = re.search(r'versionName\s+["\']([^"\']+)["\']', content)
    code_match = re.search(r"versionCode\s+(\d+)", content)

    version_name = ver_match.group(1) if ver_match else "1.0.0"
    version_code = int(code_match.group(1)) if code_match else 1

    payload = {
        "app": "Jarvis Assistant",
        "versionName": version_name,
        "versionCode": version_code,
        "apkPath": f"builds/jarvis-v{version_name}.apk",
        "latestApkPath": "builds/jarvis-latest.apk",
        "builtAtUtc": datetime.now(timezone.utc).isoformat(),
    }

    with open(OUTPUT_FILE, "w", encoding="utf-8") as f:
        json.dump(payload, f, indent=2)
    print(f"Generated {OUTPUT_FILE} for v{version_name} ({version_code})")


if __name__ == "__main__":
    main()
