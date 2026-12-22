#!/usr/bin/env python3
"""Upload the mod's jars to CurseForge. Dry run by default; --upload really sends."""
import argparse, hashlib, http.client, json, os, re, subprocess, sys, uuid
import urllib.error, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BASE = "https://minecraft.curseforge.com"
PROJECT = 1844145
TIMEOUT = 120
UA = "ShowMyMusic-release/1.0"
PUBLISHED = os.path.join(ROOT, "tools", "published.json")
FABRIC_RELATIONS = [{"slug": "fabric-api", "type": "requiredDependency"},
                    {"slug": "modmenu", "type": "optionalDependency"}]


class Problem(Exception):
    pass


def read_version():
    for line in open(os.path.join(ROOT, "gradle.properties")):
        if line.startswith("mod_version="):
            return line.split("=", 1)[1].strip()
    raise Problem("mod_version not found in gradle.properties")


def changelog(readme, version):
    m = re.search(r"^### " + re.escape(version) + r"[ \t]*\n(.*?)(?=^#{1,3} |\Z)", readme, re.M | re.S)
    text = m.group(1).strip() if m else ""
    if not text:
        raise Problem(f"README.md has no (or an empty) '### {version}' section")
    return text


def list_targets():
    d = os.path.join(ROOT, "versions")
    ts = [t for t in os.listdir(d) if re.fullmatch(r"(fabric|neoforge)-\d+(\.\d+)+", t)]
    return sorted(ts, key=lambda t: (t.split("-")[0], [int(x) for x in t.split("-")[1].split(".")]))


def split(target):
    return target.split("-", 1)  # loader, minecraft version


def groups():
    """{lead: [every target that runs the lead's jar, lead first]}, from also_runs_on in the lead's gradle.properties."""
    out = {}
    for t in list_targets():  # oldest first, so a lead comes before its members
        if any(t in g for g in out.values()):
            continue
        extra = []
        with open(os.path.join(ROOT, "versions", t, "gradle.properties")) as f:
            for line in f:
                if line.startswith("also_runs_on="):
                    extra = line.split("=", 1)[1].split()
        out[t] = [t] + [f"{split(t)[0]}-{mc}" for mc in extra]
    return out


def lead_of(target):
    return next(lead for lead, group in groups().items() if target in group)


def jar_path(lead, version):
    group = groups()[lead]
    name = lead + (f"-to-{split(group[-1])[1]}" if len(group) > 1 else "")
    return os.path.join(ROOT, "versions", lead, "build", "libs", f"show-my-music-{name}-{version}.jar")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def test_problem(report, target, jar):
    # fails closed: anything but a dict entry with passed is True and a matching sha256 is a problem
    r = report.get(target) if isinstance(report, dict) else None
    if not isinstance(r, dict) or r.get("passed") is not True:
        return f"{target}: no passed in-game test in build/test-report/results.json"
    if r.get("sha256") != sha256(jar):
        return f"{target}: jar changed since its in-game test (sha256 differs)"


def group_problems(report, group, jar):
    """Every version that gets this jar needs its own passed test with exactly this file."""
    return [p for t in group if (p := test_problem(report, t, jar))]


def pick_id(versions, types, name, match):
    """Id of the one version called `name` whose type slug satisfies `match`."""
    slugs = {t["id"]: t["slug"] for t in types}
    ids = {v["id"] for v in versions if v["name"] == name and match(slugs.get(v["gameVersionTypeID"], ""))}
    if len(ids) != 1:
        raise Problem(f"CurseForge version '{name}': {'not found' if not ids else 'ambiguous ' + str(sorted(ids))}")
    return ids.pop()


def game_version_ids(versions, types, lead):
    loader, mc = split(lead)
    java = "Java 21" if mc.startswith("1.21") else "Java 25"
    want = [(split(t)[1], lambda s: s.startswith("minecraft-")) for t in groups()[lead]]
    want += [({"fabric": "Fabric", "neoforge": "NeoForge"}[loader], lambda s: s == "modloader"),
            ("Client", lambda s: s == "environment"), ("Server", lambda s: s == "environment"),
            (java, lambda s: s == "java")]
    ids, errs = [], []
    for name, match in want:
        try:
            ids.append(pick_id(versions, types, name, match))
        except Problem as e:
            errs.append(str(e))
    if errs:
        raise Problem("; ".join(errs))
    return ids


def metadata(lead, version, log, ids):
    loader, mc = split(lead)
    last = split(groups()[lead][-1])[1]
    if last != mc:
        mc += "\u2013" + last
    m = {"changelog": log, "changelogType": "markdown", "gameVersions": ids, "releaseType": "release",
         "displayName": f"Show My Music {version} ({'Fabric' if loader == 'fabric' else 'NeoForge'} {mc})"}
    if loader == "fabric":
        m["relations"] = {"projects": FABRIC_RELATIONS}
    return m


def multipart(meta, filename, data):
    b = uuid.uuid4().hex
    head = lambda extra: f"--{b}\r\nContent-Disposition: form-data; name={extra}\r\n"
    body = (head('"metadata"').encode() + b"\r\n" + json.dumps(meta).encode() + b"\r\n"
            + head(f'"file"; filename="{filename}"').encode() + b"Content-Type: application/java-archive\r\n\r\n"
            + data + f"\r\n--{b}--\r\n".encode())
    return body, f"multipart/form-data; boundary={b}"


def request(path, body=None, ctype=None):
    req = urllib.request.Request(BASE + path, data=body, headers={"User-Agent": UA})
    if body is not None:
        req.add_header("Content-Type", ctype)
    with urllib.request.urlopen(req, timeout=TIMEOUT) as r:
        return json.loads(r.read())


def load_published():
    try:
        return json.load(open(PUBLISHED))
    except FileNotFoundError:
        return {}


def save_published(pub, version, target, file_id):
    pub.setdefault(version, {})[target] = file_id
    tmp = PUBLISHED + ".tmp"
    with open(tmp, "w") as f:
        json.dump(pub, f, indent=2)
        f.write("\n")
    os.replace(tmp, PUBLISHED)


def git_problems():
    def git(*a):
        return subprocess.run(["git", "-C", ROOT, *a], capture_output=True, text=True)
    out = []
    if git("fetch", "-q", "origin", "main").returncode:
        out.append("git fetch origin main failed, so origin/main may be stale")
    st = git("status", "--porcelain", "--", ".", ":!tools/published.json")
    if st.returncode or st.stdout.strip():
        out.append("git status is not clean (or git failed): " + (st.stdout.strip().replace("\n", ", ") or st.stderr.strip()))
    if git("merge-base", "--is-ancestor", "HEAD", "origin/main").returncode:
        out.append("HEAD is not on origin/main")
    return out


def pending(targets, published, version):
    done = published.get(version, {})
    return [t for t in targets if t not in done]


def upload_one(meta, jar):
    """Returns file id; raises Problem(msg, uncertain)."""
    body, ctype = multipart(meta, os.path.basename(jar), open(jar, "rb").read())
    try:
        r = request(f"/api/projects/{PROJECT}/upload-file", body, ctype)
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            msg = json.loads(raw).get("errorMessage") or raw.decode(errors="replace")
        except ValueError:
            msg = raw.decode(errors="replace")[:300]
        # 5xx: the server may have stored the file before failing
        raise Problem(f"CurseForge said HTTP {e.code}: {msg}", e.code >= 500)
    except (OSError, http.client.HTTPException) as e:  # timeout, reset, lost connection
        raise Problem(f"connection problem: {e}", True)
    if not isinstance(r, dict) or not isinstance(r.get("id"), int):
        raise Problem(f"unexpected CurseForge reply: {str(r)[:200]}", True)
    return r["id"]


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--upload", action="store_true", help="really upload (default: dry run)")
    ap.add_argument("--only", nargs="+", metavar="TARGET", help="only these targets, e.g. fabric-26.4")
    ap.add_argument("--self-check", action="store_true")
    a = ap.parse_args(argv)
    if a.self_check:
        return self_check()

    version, problems = read_version(), []
    shared = groups()
    all_targets = list(shared)  # one file per lead
    if a.only:
        bad = [t for t in a.only if t not in list_targets()]
        if bad:
            sys.exit("unknown target(s): " + ", ".join(bad))
        covered = [f"{t} has no jar of its own, {os.path.basename(jar_path(lead_of(t), version))} covers it: "
                   f"use --only {lead_of(t)}" for t in a.only if t not in shared]
        if covered:
            sys.exit("\n".join(covered))
        all_targets = [t for t in all_targets if t in a.only]
    published = load_published()
    targets = pending(all_targets, published, version)

    log = ""
    try:
        log = changelog(open(os.path.join(ROOT, "README.md")).read(), version)
    except Problem as e:
        problems.append(str(e))
    try:
        report = json.load(open(os.path.join(ROOT, "build", "test-report", "results.json")))
    except (OSError, ValueError):
        report = None
        problems.append("build/test-report/results.json is missing or unreadable")
    try:
        types, versions = request("/api/game/version-types"), request("/api/game/versions")
    except (OSError, ValueError, http.client.HTTPException) as e:
        types = versions = []
        problems.append(f"could not read CurseForge game versions: {e}")
    problems += git_problems()

    plan = []
    for t in targets:
        jar = jar_path(t, version)
        try:
            ids = game_version_ids(versions, types, t)
        except Problem as e:
            problems.append(f"{t}: {e}")
            ids = None
        if not os.path.isfile(jar):
            problems.append(f"{t}: jar missing: {os.path.relpath(jar, ROOT)}")
            continue
        problems += group_problems(report, shared[t], jar)
        if ids is None:
            continue
        plan.append((t, jar, metadata(t, version, log, ids)))

    print(f"Show My Music {version} -> CurseForge project {PROJECT} ({'UPLOAD' if a.upload else 'dry run'})")
    for t in all_targets:
        if t not in targets:
            print(f"  {t}: already published (file {published[version][t]}), skipped")
    for t, jar, m in plan:
        loader, mc = split(t)
        java = "21" if mc.startswith("1.21") else "25"
        rel = ", ".join(f"{r['slug']} ({r['type']})" for r in m.get("relations", {}).get("projects", [])) or "none"
        mcs = ", ".join(split(x)[1] for x in shared[t])
        print(f"  {t}: {os.path.getsize(jar) / 1e6:.2f} MB | Minecraft {mcs} | {loader} | Java {java} | relations: {rel}\n"
              f"      {m['displayName']}")
    print("\nChangelog:\n" + (log or "(none)"))
    if problems:
        print(f"\n{len(problems)} problem(s):")
        for p in problems:
            print("  - " + p)
        if a.upload:
            print("Nothing was uploaded.")
            return 1
    if not a.upload:
        print("\nDry run: nothing was uploaded.")
        return 1 if problems else 0

    done = []
    for i, (t, jar, m) in enumerate(plan):
        try:
            fid = upload_one(m, jar)
        except Problem as e:
            msg, uncertain = e.args
            print(f"\nERROR on {t}: {msg}")
            if uncertain:
                print(f"{t} may or may not have arrived. Check the project's Files page on CurseForge before running again; "
                      "not retrying.")
            print("Uploaded this run: " + (", ".join(done) or "nothing"))
            print("Not uploaded: " + (", ".join(x[0] for x in plan[i + (1 if uncertain else 0):]) or "nothing")
                  + (f" ({t} unknown, see above)" if uncertain else ""))
            return 1
        save_published(published, version, t, fid)
        done.append(t)
        print(f"uploaded {t}: file {fid}")
    print(f"\nDone: {len(done)} file(s) uploaded.")
    return 0


def self_check():
    import tempfile
    readme = "## Changelog\n\n### 1.4.8\n\n**New**\n- a\n\n### 1.4.7\n\n- b\n- last\n"
    assert changelog(readme, "1.4.8") == "**New**\n- a"
    assert changelog(readme, "1.4.7") == "- b\n- last"
    for bad in ("1.4.9", "1.4.6"):
        try:
            changelog(readme + "### 1.4.6\n\n", bad)
            assert False
        except Problem:
            pass
    types = [{"id": 1, "name": "x", "slug": "minecraft-1-21"}, {"id": 2, "name": "x", "slug": "addons"},
             {"id": 3, "name": "x", "slug": "modloader"}, {"id": 4, "name": "x", "slug": "environment"},
             {"id": 5, "name": "x", "slug": "java"}, {"id": 6, "name": "x", "slug": "minecraft-26"}]
    V = lambda i, t, n: {"id": i, "gameVersionTypeID": t, "name": n}
    versions = [V(10, 2, "1.21.1"), V(11, 1, "1.21.1"), V(12, 99, "1.21.1"), V(20, 3, "Fabric"), V(21, 3, "NeoForge"),
                V(30, 4, "Client"), V(31, 4, "Server"), V(40, 5, "Java 21"), V(41, 5, "Java 25"), V(50, 6, "26.4")]
    assert game_version_ids(versions, types, "fabric-1.21.1") == [11, 20, 30, 31, 40]
    assert game_version_ids(versions, types, "neoforge-26.4") == [50, 21, 30, 31, 41]
    try:
        game_version_ids(versions + [V(13, 1, "1.21.1")], types, "fabric-1.21.1")
        assert False
    except Problem as e:
        assert "ambiguous" in str(e)
    mf = metadata("fabric-1.21.1", "1.4.8", "log", [1])
    assert mf["displayName"] == "Show My Music 1.4.8 (Fabric 1.21.1)" and mf["relations"]["projects"] == FABRIC_RELATIONS
    assert mf["releaseType"] == "release" and mf["changelogType"] == "markdown"
    mn = metadata("neoforge-26.4", "1.4.8", "log", [1])
    assert mn["displayName"] == "Show My Music 1.4.8 (NeoForge 26.4)" and "relations" not in mn
    assert groups()["fabric-1.21.6"] == ["fabric-1.21.6", "fabric-1.21.7", "fabric-1.21.8"]
    assert "fabric-1.21.7" not in groups() and lead_of("fabric-1.21.8") == "fabric-1.21.6"
    assert lead_of("neoforge-1.21.6") == "neoforge-1.21.6" and lead_of("neoforge-1.21.8") == "neoforge-1.21.7"
    assert jar_path("fabric-1.21.6", "1.4.8").endswith("show-my-music-fabric-1.21.6-to-1.21.8-1.4.8.jar")
    assert jar_path("fabric-1.21.1", "1.4.8").endswith("show-my-music-fabric-1.21.1-1.4.8.jar")
    group_versions = versions + [V(60, 1, "1.21.6"), V(61, 1, "1.21.7"), V(62, 1, "1.21.8")]
    assert game_version_ids(group_versions, types, "fabric-1.21.6") == [60, 61, 62, 20, 30, 31, 40]
    try:
        game_version_ids(group_versions[:-1], types, "fabric-1.21.6")
        assert False
    except Problem as e:
        assert "1.21.8" in str(e)
    assert metadata("fabric-1.21.6", "1.4.8", "log", [1])["displayName"] == "Show My Music 1.4.8 (Fabric 1.21.6\u20131.21.8)"
    body, ct = multipart({"a": 1}, "x.jar", b"JAR\x00")
    b = ct.split("boundary=")[1].encode()
    assert body.count(b"--" + b) == 3 and body.endswith(b"--" + b + b"--\r\n")
    assert b'name="file"; filename="x.jar"\r\nContent-Type: application/java-archive\r\n\r\nJAR\x00\r\n' in body
    assert b'name="metadata"\r\n\r\n{"a": 1}\r\n' in body
    with tempfile.TemporaryDirectory() as d:
        jar = os.path.join(d, "a.jar")
        open(jar, "wb").write(b"one")
        rep = {"t": {"passed": True, "sha256": sha256(jar)}}
        assert test_problem(rep, "t", jar) is None
        open(jar, "wb").write(b"two")
        assert "changed" in test_problem(rep, "t", jar)
        good = rep["t"]
        for bad in (None, {}, [], {"t": []}, {"t": "x"}, {"t": dict(good, passed=False)},
                    {"t": dict(good, passed="false")}, {"t": dict(good, passed=1)},
                    {"t": dict(good, sha256="0" * 64)}, {"other": good}):
            assert test_problem(bad, "t", jar), bad
        good = {"passed": True, "sha256": sha256(jar)}
        assert group_problems({"a": good, "b": good}, ["a", "b"], jar) == []
        for other in (None, dict(good, sha256="0" * 64), dict(good, passed=False)):
            found = group_problems({"a": good, "b": other}, ["a", "b"], jar)
            assert len(found) == 1 and found[0].startswith("b:"), found
    assert pending(["a", "b", "c"], {"1.4.8": {"b": 5}, "1.4.7": {"a": 1}}, "1.4.8") == ["a", "c"]
    print("self-check ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
