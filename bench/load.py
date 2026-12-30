"""Closed-loop HTTP workload. Use only on a dedicated, empty local FinCore DB."""
import concurrent.futures
import http.client
import json
import math
import os
import threading
import time
import uuid
from collections import Counter

PORT = int(os.getenv("PORT", "8080"))
CLIENTS = 24
COUNT = 4200
clock = time.perf_counter
local = threading.local()


def uid():
    return str(uuid.uuid4())


def request(path, data=None, token=None, key=None):
    if not hasattr(local, "conn"):
        local.conn = http.client.HTTPConnection("127.0.0.1", PORT, timeout=15)
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if key:
        headers["Idempotency-Key"] = key
    local.conn.request("GET" if data is None else "POST", "/api/" + path,
                       None if data is None else json.dumps(data), headers)
    response = local.conn.getresponse()
    body = response.read()
    if response.status != 200:
        raise RuntimeError(response.status, body[:150])
    return json.loads(body)


def setup(i):
    token = request("auth/register", {"email": uid()+"@example.org", "password": uid()})["accessToken"]
    account = request("accounts", {"label": f"Bench {i}"}, token)["id"]
    request(f"accounts/{account}/deposits", {"amount": 1000000}, token, uid())
    return account, token


def phase(name, n):
    gate = threading.Barrier(CLIENTS+1)

    def client(i):
        account, token = users[i]
        body = {"source": account, "destination": users[(i+1) % CLIENTS][0], "amount": 100}
        samples = []
        errors = Counter()
        gate.wait()
        for _ in range(n):
            start = clock()
            try:
                receipt = request("transfers", body, token, uid())
                assert all(receipt[k] == v for k, v in body.items())
                samples.append((clock()-start)*1000)
            except Exception as e:
                errors[str(e)[:120]] += 1
        return samples, errors

    with concurrent.futures.ThreadPoolExecutor(CLIENTS) as pool:
        jobs = [pool.submit(client, i) for i in range(CLIENTS)]
        start = clock()
        gate.wait()
        results = [job.result() for job in jobs]
        elapsed = clock()-start
    times = sorted(t for samples, _ in results for t in samples)
    failures = sum((errors for _, errors in results), Counter())
    stats = {"attempts": n*CLIENTS, "success": len(times), "errors": dict(failures),
             "seconds": round(elapsed, 4), "success_per_sec": round(len(times)/elapsed, 2)}
    for p in (50, 95, 99, 100):
        if times:
            stats[f"p{p}_ms"] = round(times[math.ceil(len(times)*p/100)-1], 3)
    print(name, stats, flush=True)
    return stats


if __name__ == "__main__":
    users = [setup(i) for i in range(CLIENTS)]
    report = {"clients": CLIENTS, "warmup": phase("warmup", 100), "measured": phase("measured", COUNT)}
    report["wrong_final_balances"] = sum(
        request("accounts/"+a, token=t)["balance"] != 1000000 for a, t in users)
    print(json.dumps(report, indent=2))
    with open("bench/http.json", "w") as out:
        json.dump(report, out, indent=2)
    assert not report["wrong_final_balances"] and not any(report[k]["errors"] for k in ("warmup","measured"))
