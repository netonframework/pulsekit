"""Observe LiveReplicaRaceTest in a disposable stack with no other online users."""
import argparse
import os
import subprocess
import time


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--redis-port", type=int, required=True)
    parser.add_argument("--rounds", type=int, default=80)
    args = parser.parse_args()
    if not 1024 <= args.redis_port <= 65535 or args.rounds < 1:
        parser.error("Invalid test port or number of rounds")
    if os.getenv("PGHOST") != "127.0.0.1" or not os.getenv("PGDATABASE"):
        parser.error("Select the disposable PGDATABASE on PGHOST=127.0.0.1")
    redis = ["redis-cli", "-h", "127.0.0.1", "-p", str(args.redis_port),
             "--scan", "--pattern", "neton:pulse:online:*"]

    def cache():
        output = subprocess.check_output(redis, text=True, timeout=5)
        return {key.removeprefix("neton:pulse:online:") for key in output.splitlines()}

    if cache():
        parser.error("Start with an empty online namespace")
    stable = transitions = mismatch = overlap = active_samples = 0
    owners = set()
    with subprocess.Popen(["psql", "-XAtq", "-v", "ON_ERROR_STOP=1"], text=True,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as db:
        def active():
            print("SELECT coalesce(string_agg(connection_id,','),'') FROM pulse_client_connections "
                  "WHERE project_id='pulse_ab25_1' AND device_id='replica-race' "
                  "AND disconnected_at IS NULL;", file=db.stdin, flush=True)
            line = db.stdout.readline()
            if not line:
                raise RuntimeError("PostgreSQL observer stopped")
            return set(filter(None, line.strip().split(",")))

        cmd = ["./gradlew", "-PliveIngest=true", ":pulsekit:jvmTest", "--rerun",
               "--tests", "pulse.LiveReplicaRaceTest", "--max-workers=2"]
        with subprocess.Popen(cmd) as worker:
            while worker.poll() is None:
                before = active()
                keys = cache()
                after = active()
                overlap += int(max(len(before), len(after)) > 1)
                if before == after:
                    stable += 1
                    mismatch += int(keys != after)
                    if after == keys and after:
                        owners.update(after)
                        active_samples += 1
                else:
                    transitions += 1
                time.sleep(.04)
            result = worker.returncode
        remaining = bool(active() or cache())
    print(f"stable={stable} active={active_samples} transitions={transitions} "
          f"mismatch={mismatch} overlap={overlap} observed_owners={len(owners)} remaining={remaining}")
    if result or mismatch or overlap or remaining or len(owners) < args.rounds:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
