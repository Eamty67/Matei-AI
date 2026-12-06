#!/usr/bin/env python3
"""Download public CSV fixtures/results and publish a dated JSON snapshot.
No football API key or paid feed is used. Missing source files are skipped, never fabricated.
"""
import csv, io, json, urllib.request
from datetime import datetime, timezone, date, timedelta

BASE = "https://raw.githubusercontent.com/oladeeayo/open-matchday/master/data/{league}/{kind}_2627.csv"
LEAGUES = {
 "ENG_1_premier-league":"Premier League","ESP_1_la-liga":"La Liga","GER_1_bundesliga":"Bundesliga",
 "ITA_1_serie-a":"Serie A","FRA_1_ligue-1":"Ligue 1","NED_1_eredivisie":"Eredivisie",
 "POR_1_primeira-liga":"Primeira Liga","BEL_1_pro-league":"Belgian Pro League",
 "TUR_1_super-lig":"Süper Lig","GRE_1_super-league":"Super League Greece",
 "AUT_1_bundesliga":"Austrian Bundesliga","SUI_1_super-league":"Swiss Super League",
 "DEN_1_superliga":"Danish Superliga","SCO_1_premiership":"Scottish Premiership",
 "CZE_1_chance-liga":"Czech First League","CRO_1_hnl":"Croatian HNL",
 "POL_1_ekstraklasa":"Polish Ekstraklasa","ROU_1_liga-1":"Romanian Liga 1",
 "UKR_1_premier-league":"Ukrainian Premier League",
 "UEFA_1_champions-league":"UEFA Champions League",
 "UEFA_1_europa-league":"UEFA Europa League",
 "UEFA_1_conference-league":"UEFA Conference League"
}
def download(url):
    req=urllib.request.Request(url,headers={"User-Agent":"AI-Hub-Fotbal/1.0 (personal research; source attribution in app)"})
    with urllib.request.urlopen(req,timeout=25) as r: return r.read().decode("utf-8-sig")
def rows_for(league,kind):
    url=BASE.format(league=league,kind=kind)
    try: raw=download(url)
    except Exception as e:
        print("SKIP",league,kind,str(e)); return []
    try: return list(csv.DictReader(io.StringIO(raw)))
    except Exception as e:
        print("BAD CSV",league,kind,str(e)); return []
def parse_date(s):
    if not s: return None
    for fmt in ("%Y-%m-%d","%d/%m/%Y","%d-%m-%Y"):
        try: return datetime.strptime(s.strip()[:10],fmt).date()
        except ValueError: pass
    return None
today=datetime.now(timezone.utc).date()
fixtures=[]; results=[]; downloaded=0
for code,name in LEAGUES.items():
    f=rows_for(code,"fixtures")
    r=rows_for(code,"results")
    if f or r: downloaded+=1
    for row in f:
        d=parse_date(row.get("date",""))
        home=(row.get("home") or "").strip(); away=(row.get("away") or "").strip()
        if d and today <= d <= today+timedelta(days=7) and home and away:
            fixtures.append({"date":d.isoformat(),"time":(row.get("time") or "").strip(),"home":home,"away":away,"competition":name,"source":"Open Matchday"})
    for row in r:
        d=parse_date(row.get("date",""))
        home=(row.get("home") or "").strip(); away=(row.get("away") or "").strip()
        if d and d>=today-timedelta(days=365) and home and away:
            results.append({"date":d.isoformat(),"home":home,"away":away,"competition":name,
              "homeGoals":row.get("ft_home") or None,"awayGoals":row.get("ft_away") or None,
              "cornersHome":row.get("home_corners") or None,"cornersAway":row.get("away_corners") or None,
              "yellowHome":row.get("home_yellow") or None,"yellowAway":row.get("away_yellow") or None,
              "shotsHome":row.get("home_shots") or None,"shotsAway":row.get("away_shots") or None,
              "source":row.get("source") or "Open Matchday"})
if downloaded==0: raise SystemExit("No public CSV source could be downloaded; refusing to publish an empty snapshot.")
payload={"generatedAt":datetime.now(timezone.utc).isoformat(),"source":"https://github.com/oladeeayo/open-matchday","licenseNote":"Personal informational use; respect upstream provider terms and attribution. Null means unavailable, not zero.","leaguesDownloaded":downloaded,"fixtures":sorted(fixtures,key=lambda x:(x["date"],x["time"])),"results":sorted(results,key=lambda x:x["date"],reverse=True)}
with open("data/football-data.json","w",encoding="utf-8") as f: json.dump(payload,f,ensure_ascii=False,separators=(",",":"))
print("Published",len(fixtures),"fixtures and",len(results),"historical results from",downloaded,"competitions.")
