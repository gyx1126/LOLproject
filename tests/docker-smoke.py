"""Run with Python 3 in Linux/WSL and an MP4 at least 10 seconds long."""
import hashlib
import json
import os
import secrets
import subprocess
import sys
import time
import tempfile
from pathlib import Path
from urllib.request import build_opener, ProxyHandler

video = Path(sys.argv[1]).resolve(strict=True)
os.chdir(Path(__file__).resolve().parents[1])
client = build_opener(ProxyHandler({}))
port = os.getenv("REPLAY_PORT", "18768")
base = "http://127.0.0.1:" + port

def request(path, post=False, raw=False):
    with client.open(base + path, b"" if post else None, timeout=30) as r:
        return r.read() if raw else json.load(r)

def run(mode):
    full = mode == "full"
    prefix = "lra-test-" + secrets.token_hex(5)
    project = prefix + "-" + mode
    scratch = tempfile.TemporaryDirectory()
    credentials = scratch.name + "/test.env"
    env = dict(os.environ, REPLAY_PORT=port, REPLAY_STACK=prefix, REPLAY_ENV_FILE=credentials)
    for name in ("ROOT_PASS","DB_PASS","CACHE_PASS","QUEUE_PASS"):
        env.pop(name,None)
    cmd = ["docker","compose","-p",project,"-f","compose.yaml"]
    if full:
        cmd.extend(["--env-file",credentials,"-f","compose.full.yaml"])

    def compose(*args, capture=False):
        return subprocess.run(cmd + list(args), env=env, check=True,
                              stdout=subprocess.PIPE if capture else None).stdout

    def start():
        subprocess.run(["sh","deploy.sh",mode],env=env,check=True)
        assert b"<html" in request("/",raw=True)

    def upload():
        return json.loads(subprocess.check_output(["curl","--noproxy","*","-fsS","-F",
                          'video=@"'+str(video)+'"',base+"/api/replays"]))

    try:
        start()
        config = json.loads(compose("config","--format","json",capture=True))["services"]
        assert len(config)==(4 if full else 1)
        assert config["app"]["ports"][0]["host_ip"]=="127.0.0.1"
        assert all("ports" not in s for k,s in config.items() if k!="app")
        assert config["app"]["environment"]["REPLAY_STORE"]==("mysql" if full else "sqlite")

        item = upload()
        assert not item["duplicate"]
        path = "/api/replays/"+item["id"]
        job = request(path+"/frame-jobs?atMs=9600",True)
        for _ in range(120):
            result = request(job["statusUrl"])
            if result["state"]=="SUCCEEDED":
                break
            assert result["state"]!="FAILED",result
            time.sleep(1)
        png = request(result["resultUrl"],raw=True)
        assert png.startswith(b"\x89PNG")
        if full:
            request("/api/reports")
            assert int(compose("exec","-T","redis","redis-cli","dbsize",capture=True))>0
            assert b"lol.frames" in compose("exec","-T","rabbit","rabbitmqctl","list_queues","name",capture=True)
        second = request(path+"/frame-jobs?atMs=8400",True)
        assert second["state"] in ("QUEUED","RUNNING")
        compose("kill","-s","SIGKILL","app")
        compose("up","-d","--wait","--wait-timeout","180")
        for _ in range(160):
            state = request(second["statusUrl"])["state"]
            if state=="SUCCEEDED":
                break
            assert state!="FAILED"
            time.sleep(1)
        assert state=="SUCCEEDED"
        print(mode,"recovered",second["state"],flush=True)
        subprocess.run(["sh","deploy.sh",mode,"down"],env=env,check=True)
        start()
        assert request("/api/replays")["items"][0]["available"]
        assert request(job["statusUrl"])["state"]=="SUCCEEDED"
        assert png == request(result["resultUrl"],raw=True)
        assert upload()["duplicate"]
        print(mode,"PASS",hashlib.sha256(png).hexdigest(),flush=True)
    except Exception:
        compose("logs","--tail","25","app")
        raise
    finally:
        # Only the randomly named test project's volumes.
        if not full or Path(credentials).exists():
            compose("down","-v")
        scratch.cleanup()

for mode in sys.argv[2:] or ["lite","full"]:
    assert mode in ("lite","full")
    run(mode)
