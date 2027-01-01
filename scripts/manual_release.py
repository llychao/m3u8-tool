"""Plan a manual APK release without changing any branch or moving an existing tag."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

PACKAGE = "com.dsh.m3u8tool"
ANDROID = "{http://schemas.android.com/apk/res/android}"
MAX_CODE = 2100000000
SEMVER = re.compile(r"v?(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:\.(0|[1-9][0-9]*))?\Z")


def git(repo, *args):
    return subprocess.check_output(["git", "-C", str(repo), *args], text=True).strip()


def version(value):
    match = SEMVER.fullmatch(value)
    if not match:
        raise ValueError("版本格式必须为 x.y 或 x.y.z（可带 v）: " + value)
    return (int(match[1]), int(match[2]), int(match[3] or 0))


def version_text(parts):
    return ".".join(map(str, parts if parts[2] else parts[:2]))


def version_code(value):
    if not re.fullmatch(r"[1-9][0-9]*", str(value)):
        raise ValueError("versionCode 必须为正整数")
    code = int(value)
    if code > MAX_CODE:
        raise ValueError("versionCode 超出 Android 上限")
    return code


def manifest(text):
    root = ET.fromstring(text)
    if root.tag != "manifest" or root.get("package") != PACKAGE:
        raise ValueError("源码包名不是 " + PACKAGE)
    return version(root.get(ANDROID + "versionName", "")), version_code(root.get(ANDROID + "versionCode", ""))


def apk_info(text):
    match = re.search(r"^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'", text, re.M)
    if not match or match[1] != PACKAGE:
        raise ValueError("APK 包名或版本信息不符合预期")
    return version(match[3]), version_code(match[2])


def resolve(repo, source):
    source = source.strip()
    if source.startswith("refs/heads/"):
        candidates = ["refs/remotes/origin/" + source[len("refs/heads/"):]]
    elif source.startswith("refs/tags/"):
        candidates = [source]
    elif source.startswith("refs/") or not source or source.startswith("-"):
        raise ValueError("请提供分支名或 tag 名，也可使用 refs/heads/ 或 refs/tags/")
    else:
        candidates = ["refs/remotes/origin/" + source, "refs/tags/" + source]
    matches = []
    for ref in candidates:
        if subprocess.run(["git", "-C", str(repo), "check-ref-format", ref], stdout=subprocess.DEVNULL,
                          stderr=subprocess.DEVNULL).returncode:
            raise ValueError("无效源码引用")
        if not subprocess.run(["git", "-C", str(repo), "show-ref", "--verify", "--quiet", ref]).returncode:
            matches.append(ref)
    if len(matches) != 1:
        raise ValueError("源码引用不存在或分支/tag 同名，请使用完整 refs/heads/ 或 refs/tags/")
    return git(repo, "rev-parse", "--verify", matches[0] + "^{commit}")


def tag_snapshot(repo):
    return git(repo, "for-each-ref", "--format=%(refname) %(objectname)", "refs/tags").splitlines()


def plan(repo, source, requested_tag, requested_code, previous_tag, previous_badging):
    source_sha = resolve(repo, source)
    source_version, source_code = manifest(git(repo, "show", source_sha + ":AndroidManifest.xml"))
    previous_version, previous_code = apk_info(previous_badging)
    if not previous_tag.startswith("v") or version(previous_tag) != previous_version:
        raise ValueError("上一正式 Release 的 tag 与 APK 版本不一致")
    if not git(repo, "rev-parse", "--verify", "refs/tags/" + previous_tag + "^{commit}"):
        raise ValueError("上一正式 Release 的 tag 不存在")
    previous_manifest = manifest(git(repo, "show", "refs/tags/" + previous_tag + ":AndroidManifest.xml"))
    if previous_manifest != (previous_version, previous_code):
        raise ValueError("上一正式 Release 实际 APK 与 tag 中的 Manifest 不一致")
    tagged_version, tagged_code = previous_version, previous_code
    tags = tag_snapshot(repo)
    for entry in tags:
        ref, _ = entry.split(" ", 1)
        tag = ref.removeprefix("refs/tags/")
        if not tag.startswith("v") or not SEMVER.fullmatch(tag):
            continue
        # Fail closed if a stable APK tag cannot be inspected.
        _, code = manifest(git(repo, "show", ref + ":AndroidManifest.xml"))
        tagged_version = max(tagged_version, version(tag))
        tagged_code = max(tagged_code, code)
    if requested_tag.strip():
        target_version = version(requested_tag.strip())
    elif source_version > tagged_version:
        target_version = source_version
    else:
        # App releases historically use 2.43, 2.44, ...; preserve that convention.
        target_version = ((tagged_version[0], tagged_version[1], tagged_version[2]+1)
                          if tagged_version[2] else (tagged_version[0], tagged_version[1]+1, 0))
    if target_version <= tagged_version or target_version < source_version:
        raise ValueError("新版本必须大于已存在的正式版本/tag，且不得低于源码版本")
    target_code = version_code(requested_code.strip()) if requested_code.strip() else max(source_code, tagged_code + 1)
    target_code = version_code(target_code)
    if target_code <= tagged_code or target_code < source_code:
        raise ValueError("versionCode 必须大于所有既有正式版本，并且不得低于源码版本")
    # Preserve explicitly requested x.y.z text and exact pre-bumped source version text.
    if requested_tag.strip():
        target_name=requested_tag.strip().removeprefix("v")
    elif source_version > tagged_version:
        target_name=ET.fromstring(git(repo,"show",source_sha+":AndroidManifest.xml")).get(ANDROID+"versionName")
    else:
        target_name=version_text(target_version)
    tag = "v" + target_name
    return dict(source_sha=source_sha, tag=tag, version=target_name,
                code=target_code, previous_tag=previous_tag, previous_code=previous_code, tags=tags)


def patch_manifest(path, planned):
    original = path.read_text(encoding="utf-8")
    new = original
    for name, value in (("versionName", planned["version"]), ("versionCode", planned["code"])):
        new, count = re.subn(r'(android:' + name + r'=")[^"]*(")',
                             lambda m: m[1] + str(value) + m[2], new)
        if count != 1:
            raise ValueError("Manifest 中版本字段不唯一: " + name)
    if manifest(new) != (version(planned["version"]), planned["code"]):
        raise ValueError("Manifest 版本写入失败")
    if new != original:
        path.write_text(new, encoding="utf-8")



def patch_smoke_version(path, old_code, planned):
    """Old source tags may hard-code the APK code assertion in test.sh."""
    if not path.is_file():
        raise ValueError("所选源码缺少 test.sh，无法安全验证")
    original=path.read_text(encoding="utf-8")
    pattern=r"versionCode='([0-9]+)'"
    matches=re.findall(pattern,original)
    if matches and any(int(value)!=old_code for value in matches):
        raise ValueError("源码的 test.sh 版本断言与 Manifest 不一致")
    updated=re.sub(pattern,lambda m:"versionCode='"+str(planned["code"])+"'",original)
    if updated!=original:
        path.write_text(updated,encoding="utf-8")

def verify_unchanged(repo, planned, latest_tag):
    if latest_tag != planned["previous_tag"] or tag_snapshot(repo) != planned["tags"]:
        raise ValueError("构建期间已有 tag 或正式 Release 变化，请重新运行，避免降级/竞争")


def verify_apk(badging, planned):
    exact=re.search(r"^package: .*?versionName='([^']+)'",badging,re.M)
    if not exact or exact[1]!=planned["version"] or apk_info(badging) != (version(planned["version"]), planned["code"]):
        raise ValueError("新 APK 包名或版本与发布计划不一致")


def main():
    p = argparse.ArgumentParser()
    sub = p.add_subparsers(dest="command", required=True)
    create = sub.add_parser("prepare")
    create.add_argument("--repo", type=Path, required=True)
    create.add_argument("--source-ref", required=True)
    create.add_argument("--release-tag", default="")
    create.add_argument("--version-code", default="")
    create.add_argument("--previous-tag", required=True)
    create.add_argument("--previous-badging", type=Path, required=True)
    create.add_argument("--plan", type=Path, required=True)
    create.add_argument("--build-dir", type=Path, required=True)
    check = sub.add_parser("verify-apk")
    check.add_argument("--plan", type=Path, required=True)
    check.add_argument("--badging", type=Path, required=True)
    race = sub.add_parser("verify-unchanged")
    race.add_argument("--repo", type=Path, required=True)
    race.add_argument("--plan", type=Path, required=True)
    race.add_argument("--latest-tag", required=True)
    a = p.parse_args()
    if a.command == "prepare":
        data = plan(a.repo, a.source_ref, a.release_tag, a.version_code, a.previous_tag,
                    a.previous_badging.read_text())
        subprocess.run(["git", "-C", str(a.repo), "worktree", "add", "--detach",
                        str(a.build_dir), data["source_sha"]], check=True)
        old_code=manifest((a.build_dir/"AndroidManifest.xml").read_text())[1]
        patch_manifest(a.build_dir / "AndroidManifest.xml", data)
        patch_smoke_version(a.build_dir/"test.sh",old_code,data)
        a.plan.write_text(json.dumps(data, ensure_ascii=False) + "\n")
        env = os.environ.get("GITHUB_ENV")
        if env:
            with open(env, "a", encoding="utf-8") as f:
                f.write(f"BUILD_DIR={a.build_dir}\nRELEASE_TAG={data['tag']}\n"
                        f"RELEASE_VERSION={data['version']}\nRELEASE_CODE={data['code']}\n"
                        f"RELEASE_SOURCE_SHA={data['source_sha']}\nPREVIOUS_TAG={data['previous_tag']}\n")
        print(f"source={data['source_sha']} tag={data['tag']} versionCode={data['code']}")
    else:
        data = json.loads(a.plan.read_text())
        if a.command == "verify-apk":
            verify_apk(a.badging.read_text(), data)
        else:
            verify_unchanged(a.repo, data, a.latest_tag)


if __name__ == "__main__":
    main()
