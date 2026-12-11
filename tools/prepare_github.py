"""Prepare the public Android source and mobile download link locally."""

import argparse
from pathlib import Path
import re
import zipfile


ROOT = Path(__file__).resolve().parents[1]
PUBLIC_FILES = (
    "PRIVACY.md", "docs/media/quick-tour.mp4",
    ".gitignore", "android/gradlew", "android/gradlew.bat",
    "android/build.gradle.kts", "android/settings.gradle.kts", "android/gradle.properties",
    "android/prepare_model.py", "android/gradle/wrapper/gradle-wrapper.jar",
    "android/gradle/wrapper/gradle-wrapper.properties", "android/app/build.gradle.kts",
    "android/app/src/main/assets/Read-KakaoTalk-Message-LICENSE.txt",
    "android/app/src/main/assets/veil/LICENSE", "android/app/src/main/assets/veil/NOTICE.txt",
    "android/app/src/main/assets/veil/vocab.txt", "docs/PUBLIC_README.md",
    "docs/PUBLICATION.md", "docs/media/talk-plugin-banner.svg", "tools/prepare_github.py",
    "docs/media/capture-settings.png", "docs/media/capture-permissions.png", "docs/media/drive-connect.png",
    "shortcuts/README.md", "shortcuts/MANUAL.md", "shortcuts/build.py", "shortcuts/Code.gs", "shortcuts/TalkPlugin-Drive.unsigned.plist",
    "shortcuts/sign.sh", "shortcuts/template_test.py", "shortcuts/MaskTests.swift", "shortcuts/receiver.test.cjs",
)


def prepare(repository, destination):
    if not re.fullmatch(r"[A-Za-z0-9-]+/[A-Za-z0-9_.-]+", repository) or repository.split("/")[1] in (".", ".."):
        raise ValueError("Use a GitHub repository in owner/name form.")
    destination.mkdir(parents=True, exist_ok=True)
    url = f"https://github.com/{repository}/releases/latest/download/talk-plugin.apk"
    template = (ROOT / "docs/PUBLIC_README.md").read_text(encoding="utf-8")
    start = template.index("<!-- mobile-install-link -->")
    end = template.index("<!-- /mobile-install-link -->") + len("<!-- /mobile-install-link -->")
    readme = template[:start] + f"**[갤럭시용 톡플러그인 받기 (APK)]({url})**" + template[end:]
    # The template lives in docs; the generated README lives at the repository root.
    readme = readme.replace("](media/", "](docs/media/").replace("](../android/", "](android/")
    readme = readme.replace('src="media/', 'src="docs/media/')
    readme = readme.replace("](../shortcuts/", "](shortcuts/")
    readme = readme.replace("](../PRIVACY.md)", "](PRIVACY.md)")
    (destination / "README.md").write_bytes(readme.encode("utf-8"))
    build = (ROOT / "android/app/build.gradle.kts").read_text(encoding="utf-8")
    version = re.search(r'versionName\s*=\s*"([\d.]+)"', build).group(1)
    files = {ROOT / name for name in PUBLIC_FILES}
    for pattern in ("*/java/**/*.kt", "*/AndroidManifest.xml", "main/res/**/*.xml"):
        files.update((ROOT / "android/app/src").glob(pattern))
    archive = destination / f"talk-plugin-{version}-source.zip"
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as bundle:
        bundle.writestr("README.md", readme)
        for path in sorted(files):
            bundle.write(path, path.relative_to(ROOT).as_posix())
    with zipfile.ZipFile(archive) as bundle:
        if bundle.testzip() is not None:
            raise ValueError("Source archive verification failed.")
    print(f"{archive.name}: {len(files) + 1} files")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repository", required=True)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    prepare(args.repository, args.output.resolve())
