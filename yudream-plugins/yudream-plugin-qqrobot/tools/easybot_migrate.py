"""Preview an EasyBot SQLite snapshot. Use --site for target reconciliation."""
import argparse
import collections
import contextlib
import hashlib
import json
import os
import pathlib
import re
import sqlite3
import urllib.request


def inventory(database):
    groups = collections.defaultdict(list)
    stats = collections.Counter()
    with contextlib.closing(sqlite3.connect(database.resolve().as_uri() + "?mode=ro", uri=True)) as source:
        source.execute("BEGIN")
        if source.execute("PRAGMA quick_check").fetchall() != [("ok",)] or source.execute("PRAGMA foreign_key_check").fetchone():
            raise ValueError("SQLite integrity check failed")
        for table in ("Player", "SocialAccount", "PlayerSocialAccount"):
            stats[table] = source.execute(f"SELECT count(*) FROM {table}").fetchone()[0]
        for platform, qq, name, player_uuid in source.execute("""
                SELECT s.Platform, s.Uuid, p.Name, p.Uuid FROM PlayerSocialAccount r
                JOIN SocialAccount s ON s.Id = r.SocialAccountsId JOIN Player p ON p.Id = r.UsersId
                ORDER BY s.Platform, s.Uuid, p.Id"""):
            groups[platform, qq].append({"name": name or "", "uuid": (player_uuid or "").lower()})
    if sum(map(len, groups.values())) != stats["PlayerSocialAccount"]:
        raise ValueError("Some relations could not be joined")
    return groups, stats


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("database", type=pathlib.Path)
    parser.add_argument("--limit", type=int, choices=range(1, 21), default=2)
    parser.add_argument("--site", help="Target site on localhost via SSH tunnel (admin bearer in EASYBOT_ADMIN_TOKEN)")
    parser.add_argument("--mode", choices=["plan", "apply", "rollback"], default="plan")
    args = parser.parse_args()
    if args.site and not re.fullmatch(r"http://127\.0\.0\.1:[0-9]{1,5}", args.site):
        parser.error("--site must be a loopback HTTP origin")
    if args.mode != "plan" and not args.site:
        parser.error("--site required for writes")
    groups, stats = inventory(args.database)
    roles = [role for players in groups.values() for role in players]
    names = collections.Counter(role["name"].casefold() for role in roles)
    uuids = collections.Counter(role["uuid"] for role in roles)
    batch = hashlib.sha256(json.dumps(sorted((str(platform), str(qq), role["name"], role["uuid"])
            for (platform, qq), players in groups.items() for role in players), ensure_ascii=True).encode()).hexdigest()
    for (platform, qq), players in groups.items():
        if platform != "qq" or not re.fullmatch("[1-9][0-9]{4,19}", qq or ""):
            stats["invalidSocial"] += len(players)
        elif any(not re.fullmatch(r"\w{1,16}", role["name"]) or not re.fullmatch(
                "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}", role["uuid"]) for role in players):
            stats["invalidRole"] += len(players)
        elif any(names[role["name"].casefold()] > 1 or uuids[role["uuid"]] > 1 for role in players):
            stats["sourceConflict"] += len(players)
        elif len(players) > args.limit:
            stats["overLimitAccounts"] += 1
            stats["overLimitRelations"] += len(players)
        elif args.site:
            request = urllib.request.Request(args.site + "/api/plugins/qqrobot/admin/easybot-migration",
                    data=json.dumps(dict(mode=args.mode, batch=batch, qq=qq, players=players)).encode(),
                    headers={"Content-Type": "application/json", "Authorization": os.environ["EASYBOT_ADMIN_TOKEN"]})
            with urllib.request.urlopen(request, timeout=30) as response:
                result = json.load(response)
            if result.get("code") != 200 or not isinstance(result.get("data"), dict):
                raise RuntimeError("Migration request failed; retry with the same snapshot and limit")
            stats.update(result["data"])
        else:
            stats["sourceReady"] += len(players)
    print(json.dumps(dict(batch=batch, mode=args.mode, **stats), sort_keys=True))


if __name__ == "__main__":
    main()
