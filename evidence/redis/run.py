"""Run from the root of the proof checkout with JDK 17, Maven, Redis and Python 3."""
from contextlib import contextmanager
from pathlib import Path
from tempfile import TemporaryDirectory
from xml.etree import ElementTree
import os
import re
import socket
import subprocess as sp
import time
import uuid


def redis(port, *args, raw=False):
    return sp.run(["redis-cli", "-h", "127.0.0.1", "-p", str(port), *args],
                  text=True, capture_output=True, timeout=8, check=not raw).stdout


@contextmanager
def isolated(tmp):
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    process = sp.Popen(["redis-server", "--bind", "127.0.0.1", "--port", str(port),
                        "--dir", str(tmp), "--save", "", "--appendonly", "no",
                        "--maxmemory", "260mb", "--maxmemory-policy", "noeviction",
                        "--loglevel", "warning"], stdout=sp.DEVNULL)
    try:
        for _ in range(100):
            if process.poll() is not None:
                raise RuntimeError("temporary Redis failed to start")
            if f"process_id:{process.pid}" in redis(port, "info", "server", raw=True).splitlines():
                break
            time.sleep(.1)
        else:
            raise RuntimeError("could not verify temporary Redis process")
        yield port
    finally:
        if process.poll() is None:
            process.terminate()
        process.wait(timeout=15)


def commands(port):
    text = redis(port, "info", "commandstats")
    return {k: int(v) for k, v in re.findall(r"cmdstat_(hscan|hget|hgetall):calls=(\d+)", text)}


def run(tmp, port):
    env = dict(os.environ, TEST_REDIS_PORT=str(port), TEST_REDIS_KEY="a02-proof:" + uuid.uuid4().hex)
    sp.run(["mvn", "-B", "-ntp", "-pl", ":a02-spring-boot-starter-redis", "-am", "test",
            "-Dtest=RedisMapScanIT", "-Dsurefire.failIfNoSpecifiedTests=false",
            f"-Da02.redis.testPort={port}", "-DargLine=-Xmx64m"], check=True, timeout=600, env=env)
    report, = Path("a02-framework").glob("*redis/target/surefire-reports/TEST-*RedisMapScanIT.xml")
    suite = ElementTree.parse(report).getroot()
    if [int(suite.get(k)) for k in ("tests", "failures", "errors", "skipped")] != [4, 0, 0, 0]:
        raise RuntimeError("unexpected test report")
    cp = suite.find(".//property[@name='java.class.path']").get("value")
    sp.run(["javac", "-proc:none", "-cp", cp, "-d", str(tmp), "evidence/redis/ScanCheck.java"],
           check=True, timeout=120)
    print("PASS RedisMapScanIT 4/4", flush=True)

    def call(heap, mode, expect_oom=False):
        before = commands(port)
        result = sp.run(["java", "-cp", cp + os.pathsep + str(tmp), f"-Xmx{heap}m",
                         "-Dio.netty.allocator.numDirectArenas=2", "-XX:MaxDirectMemorySize=512m",
                         "-XX:+ExitOnOutOfMemoryError", "-XX:-HeapDumpOnOutOfMemoryError", "ScanCheck", mode],
                        env=env, text=True, capture_output=True, timeout=150)
        now = commands(port)
        delta = {k: now.get(k, 0) - before.get(k, 0) for k in ("hgetall", "hscan", "hget")}
        print(f"{mode} heap={heap} MiB exit={result.returncode} calls={delta}", flush=True)
        report = result.stdout + result.stderr
        if expect_oom:
            if result.returncode == 0 or "OutOfMemoryError: Java heap space" not in report:
                raise RuntimeError("expected Java heap exhaustion in the small-heap full read")
            print("Observed expected Java heap exhaustion in 64 MiB full read", flush=True)
            return
        marker = "DATA " if mode == "write" else "PASS mode=" + mode
        lines = [line for line in report.splitlines() if line.startswith(marker)]
        if result.returncode or len(lines) != 1:
            raise RuntimeError(report[-1200:])
        print(lines[0], flush=True)
        if mode == "scan" and (delta["hscan"] < 2 or delta["hgetall"] or delta["hget"]):
            raise RuntimeError("unexpected scan command profile")
        if mode == "read" and delta["hgetall"] != 1:
            raise RuntimeError("expected exactly one HGETALL")
    call(64, "write")
    call(64, "scan")
    call(320, "read")
    call(64, "read", expect_oom=True)
    call(64, "scan")
    print("PASS independent full-read and streaming comparison", flush=True)


if __name__ == "__main__":
    with TemporaryDirectory(prefix="a02-redis-") as directory, isolated(Path(directory)) as selected:
        run(Path(directory), selected)
