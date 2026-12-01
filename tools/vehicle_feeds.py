#!/usr/bin/env python3
"""
Generates app/src/main/java/io/github/dnicotra/ovinfode/data/realtime/VehicleFeeds.kt: the public
GTFS-Realtime feeds of vehicle positions (GPS) for the timetable feeds Transitous uses, so the
trip map can show where a vehicle really is. Transitous itself publishes no vehicle positions.

Candidates come from Transitous's feed lists (https://github.com/public-transport/transitous,
feeds/<country>.json): real-time sources that are vehicle positions, and those whose operator
publishes them next to the trip updates under a known name (OpenOV's vehiclePositions.pb,
BusOne's vehicle-positions.pb, TEC's and De Lijn's vehicle-position). A feed is kept when it
answers without a key, holds vehicles with trip ids and recent positions, is small enough to load
on a phone every half minute, and its trip ids are those of Transitous's trips: a few vehicles
are looked up on Transitous's departure boards near them.

Usage, from the repository root:
    python3 tools/vehicle_feeds.py > app/src/main/java/io/github/dnicotra/ovinfode/data/realtime/VehicleFeeds.kt
Progress goes to stderr. Run it now and then: operators add and move feeds.
"""
import concurrent.futures
import gzip
import json
import re
import struct
import sys
import time
import urllib.parse
import urllib.request

COUNTRIES = ["nl", "de", "be", "fr", "it", "lu"]
FEEDS = "https://raw.githubusercontent.com/public-transport/transitous/main/feeds/{}.json"
TRANSITOUS = "https://api.transitous.org/api/v6/stoptimes?"
USER_AGENT = "Abfahrten-tools/1.0 (+https://github.com/dnicotra/OvInfoDe)"
# A phone loads the whole feed every half minute while a trip map is open.
MAX_BYTES = 600_000
MAX_MEDIAN_AGE_S = 15 * 60
VEHICLES_CHECKED = 4

# Where operators publish vehicle positions next to their trip updates.
SIBLINGS = [
    (re.compile(r"^(https://gtfs\.(?:openov|ovapi)\.nl/.*/)(?:tripUpdates|trainUpdates)\.pb$"), r"\1vehiclePositions.pb"),
    (re.compile(r"^(https://proxy\.busone\.app/[^/]+/gtfs-rt/)trip-updates\.pb$"), r"\1vehicle-positions.pb"),
    (re.compile(r"^(https://api-management-opendata-production\.azure-api\.net/api/gtfs/feed/[^/]+/rt/)trip-update(\?format=protobuf)$"), r"\1vehicle-position\2"),
]


def log(*args):
    print(*args, file=sys.stderr, flush=True)


def fetch(url, limit=MAX_BYTES + 1):
    """The response body (decompressed) and its size on the wire; None for errors or bodies over [limit]."""
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept-Encoding": "gzip"})
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            body = response.read(limit + 1)
            if len(body) > limit:
                return None, len(body)
            wire = len(body)
            if response.headers.get("Content-Encoding") == "gzip":
                body = gzip.decompress(body)
            return body, wire
    except Exception as error:  # noqa: BLE001 - any failure means: not usable
        log(f"  {url}: {error}")
        return None, 0


# --- A minimal protobuf reader: the same fields as GtfsRealtime.kt reads ---

def varint(data, i):
    result = shift = 0
    while True:
        b = data[i]
        i += 1
        result |= (b & 0x7F) << shift
        if b < 0x80:
            return result, i
        shift += 7


def fields(data):
    i = 0
    while i < len(data):
        key, i = varint(data, i)
        number, wire = key >> 3, key & 7
        if wire == 0:
            value, i = varint(data, i)
        elif wire == 1:
            value, i = data[i:i + 8], i + 8
        elif wire == 2:
            length, i = varint(data, i)
            value, i = data[i:i + length], i + length
        elif wire == 5:
            value, i = data[i:i + 4], i + 4
        else:
            raise ValueError(f"wire type {wire}")
        yield number, wire, value


def vehicles(feed):
    """(trip id, latitude, longitude, timestamp) of every vehicle with a trip and a position."""
    result = []
    for number, _, entity in fields(feed):
        if number != 2:
            continue
        for e_number, _, vehicle in fields(entity):
            if e_number != 4:
                continue
            trip_id, lat, lon, timestamp = None, None, None, 0
            for v_number, _, value in fields(vehicle):
                if v_number == 1:
                    trip_id = next((x.decode() for n, _, x in fields(value) if n == 1), None)
                elif v_number == 2:
                    for p_number, _, p in fields(value):
                        if p_number == 1:
                            lat = struct.unpack("<f", p)[0]
                        elif p_number == 2:
                            lon = struct.unpack("<f", p)[0]
                elif v_number == 5:
                    timestamp = value
            if trip_id and lat is not None and lon is not None:
                result.append((trip_id, lat, lon, timestamp))
    return result


# --- Candidates ---

def candidates():
    """(Transitous feed id, vehicle positions URL), each URL once."""
    seen = {}
    for country in COUNTRIES:
        body, _ = fetch(FEEDS.format(country), limit=5_000_000)
        if body is None:
            log(f"no feed list for {country}")
            continue
        for source in json.loads(body).get("sources", []):
            url = source.get("url")
            if source.get("spec") != "gtfs-rt" or not url or source.get("skip"):
                continue
            feed = f"{country}-{source['name']}"
            urls = [url] if "vehicle" in url.lower() else []
            urls += [pattern.sub(replacement, url) for pattern, replacement in SIBLINGS if pattern.match(url)]
            for candidate in urls:
                seen.setdefault(candidate, feed)
    return [(feed, url) for url, feed in seen.items()]


TRIP_ID = re.compile(r"^\d{8}_\d{1,2}:\d{2}_([^_]+)_(.*)$")


def matches_transitous(feed, found):
    """True when Transitous's boards near some of the vehicles list their trips under [feed]."""
    ids = {trip for trip, *_ in found}
    step = max(1, len(found) // VEHICLES_CHECKED)
    for trip, lat, lon, _ in found[::step][:VEHICLES_CHECKED]:
        query = urllib.parse.urlencode({"center": f"{lat:.6f},{lon:.6f}", "radius": 400, "n": 80})
        body, _ = fetch(TRANSITOUS + query, limit=5_000_000)
        time.sleep(0.3)
        if body is None:
            continue
        for stop_time in json.loads(body).get("stopTimes", []):
            match = TRIP_ID.match(stop_time["tripId"])
            if match and match.group(1) == feed and match.group(2) in ids:
                return True
    return False


def check(feed, url):
    body, wire = fetch(url)
    if body is None:
        return None
    try:
        found = vehicles(body)
    except Exception as error:  # noqa: BLE001
        log(f"  {feed}: not GTFS-RT ({error})")
        return None
    if not found:
        log(f"  {feed}: no vehicles with a trip")
        return None
    now = time.time()
    ages = sorted(now - t for *_, t in found if t)
    median_age = ages[len(ages) // 2] if ages else None
    if median_age is None or median_age > MAX_MEDIAN_AGE_S:
        log(f"  {feed}: positions too old ({median_age})")
        return None
    if not matches_transitous(feed, found):
        log(f"  {feed}: trip ids not found on Transitous")
        return None
    log(f"  {feed}: {len(found)} vehicles, {wire // 1024} KiB, median age {median_age:.0f} s")
    return feed, url


def main():
    found = candidates()
    log(f"{len(found)} candidates")
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        usable = sorted(f for f in pool.map(lambda c: check(*c), found) if f)
    print("package io.github.dnicotra.ovinfode.data.realtime")
    print()
    print("// Generated by tools/vehicle_feeds.py from Transitous's feed lists; do not edit by hand.")
    print()
    print("/** Public GTFS-Realtime vehicle positions by Transitous feed id (the part of a trip id after date and time). */")
    print("internal val VEHICLE_FEEDS: Map<String, String> = mapOf(")
    for feed, url in usable:
        print(f'    "{feed}" to "{url}",')
    print(")")


if __name__ == "__main__":
    main()
