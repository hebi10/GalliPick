"""Read-only check repeated immediately before restoring signing material."""
import json
import os
import re
import subprocess


def api(path):
    return json.loads(subprocess.check_output(["gh", "api", path], text=True))


def verify(env, checkout, read):
    sha = env.get("EXPECTED_MAIN_SHA", "")
    if (env.get("GITHUB_EVENT_NAME") != "workflow_dispatch" or env.get("GITHUB_REF") != "refs/heads/main"
            or not re.fullmatch("[a-f0-9]{40}", sha) or sha != env.get("GITHUB_SHA") or sha != checkout):
        raise ValueError("Manual build requires the approved, checked-out main SHA")
    repo = "repos/" + env["GITHUB_REPOSITORY"]
    for workflow in ("android.yml", "device-tests.yml"):
        path = f"{repo}/actions/workflows/{workflow}/runs?head_sha={sha}&branch=main&per_page=100"
        runs = [r for r in read(path)["workflow_runs"]
                if r.get("head_sha") == sha and r.get("head_branch") == "main"
                and r.get("event") in ("push", "workflow_dispatch")]
        latest = max(runs, key=lambda r: (r["run_number"], r["run_attempt"], r["id"]), default={})
        if latest.get("status") != "completed" or latest.get("conclusion") != "success":
            raise ValueError(f"Missing or unsuccessful latest main QA for {workflow}")
        print(f"Verified {workflow} run {latest['id']} on {sha}")
    if read(repo + "/git/ref/heads/main")["object"]["sha"] != sha:
        raise ValueError("main changed after approval")


if __name__ == "__main__":
    verify(os.environ, subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip(), api)
