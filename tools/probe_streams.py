"""Checks every address in Stations.java: does audio arrive? Run on GitHub
("Check streams" workflow); the result goes to the stream-check branch."""
import re, sys, requests

UA = {"User-Agent": "KosherRadio/1.0"}
src = open("app/src/main/java/org/kosherradio/Stations.java", encoding="utf-8").read()

def bbc(pool, station):
    p = f"as-hls-ww-live.akamaized.net/pool_{pool}/live/ww/{station}/{station}.isml/{station}-audio%3d"
    return [f"https://{p}128000.m3u8", f"https://{p}128000.norewind.m3u8", f"http://{p}96000.norewind.m3u8"]

def check(url, depth=0):
    try:
        r = requests.get(url, headers=UA, stream=True, timeout=15)
        data = b""
        for chunk in r.iter_content(4096):
            data += chunk
            if len(data) > 16384:
                break
        r.close()
        if r.status_code != 200:
            return f"HTTP {r.status_code}"
        if data.lstrip().startswith(b"#EXTM3U") and depth < 2:
            lines = [l for l in data.decode("utf-8", "replace").splitlines() if l and not l.startswith("#")]
            return check(requests.compat.urljoin(r.url, lines[-1]), depth + 1) if lines else "empty playlist"
        return "ok" if len(data) > 8000 else f"only {len(data)} bytes"
    except Exception as e:
        return "error " + type(e).__name__

bad = 0
body = src[src.index("List<Station> ALL"):src.index("public static Station byId")]
for block in re.split(r"\b(?=(?:bbc|other)\(\")", body)[1:]:
    kind = block.split("(")[0]
    sid, name, rest = re.match(r'\w+\("(\w+)", "([^"]+)", \w+,(.*)', block, re.S).groups()
    urls = []
    if kind == "bbc":
        urls += bbc(*re.match(r'\s*"(\d+)", "(\w+)"', rest).groups())
    urls += re.findall(r'"(https?://[^"]+)"', rest)
    results = [(u, check(u)) for u in urls]
    works = any(r == "ok" for _, r in results)
    bad += not works
    print(("OK  " if works else "FAIL") + f" {name}")
    for u, r in results:
        print(f"      {r:12} {u}")
print(f"\n{bad} station(s) with no working address")

# Podcasts: each feed loads and its newest episode's sound file answers
import xml.etree.ElementTree as ET
psrc = open("app/src/main/java/org/kosherradio/Podcasts.java", encoding="utf-8").read()
pbad = 0
print("\nPodcasts")
pods = [(n, f"https://podcasts.files.bbci.co.uk/{c}.rss") for _, n, c in re.findall(r'bbc\("(\w+)", "([^"]+)", "(\w+)"\)', psrc)]
pods += [(n, f) for _, n, f in re.findall(r'feed\("(\w+)", "([^"]+)", \w+,\s*"([^"]+)"\)', psrc)]
for name, feed in pods:
    try:
        x = ET.fromstring(requests.get(feed, headers=UA, timeout=20).content)
        items = x.findall("./channel/item")
        enc = items[0].find("enclosure")
        r = check(enc.get("url"))
        ok = r == "ok"
        print(("OK  " if ok else "FAIL") + f" {name}: {len(items)} episodes, newest '{items[0].findtext('title')[:50]}' {r}")
    except Exception as e:
        ok = False
        print(f"FAIL {name}: {type(e).__name__}")
    pbad += not ok
print(f"\n{pbad} podcast(s) not working")
