#!/usr/bin/env python3
"""Periodic per-match intelligence enrichment for AI HUB FOTBAL.
Uses API-Football only when its key is configured; all missing coverage is explicit.
"""
import os, json, urllib.request, urllib.parse, datetime, math
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
FEED=ROOT/"data"/"football-data.json"
KEY=os.getenv("API_FOOTBALL_KEY") or os.getenv("APISPORTS_KEY")
BASE="https://v3.football.api-sports.io"
UA="AI-Hub-Fotbal/2.1"

MARKETS=[
("1X2","Rezultat final 1X2"),("DOUBLE_CHANCE","Șansă dublă"),("DRAW_NO_BET","Rambursare la egal"),
("ASIAN_HANDICAP","Handicap asiatic"),("EUROPEAN_HANDICAP","Handicap european"),
("TOTAL_GOALS_0_5","Total goluri 0.5"),("TOTAL_GOALS_1_5","Total goluri 1.5"),
("TOTAL_GOALS_2_5","Total goluri 2.5"),("TOTAL_GOALS_3_5","Total goluri 3.5"),
("TOTAL_GOALS_4_5","Total goluri 4.5"),("BTTS","Ambele echipe marchează"),
("HOME_GOALS","Goluri echipa gazdă"),("AWAY_GOALS","Goluri echipa oaspete"),
("HOME_CLEAN_SHEET","Gazda fără gol primit"),("AWAY_CLEAN_SHEET","Oaspeții fără gol primit"),
("HT_1X2","Rezultat pauză"),("HT_DOUBLE_CHANCE","Șansă dublă la pauză"),
("HT_TOTAL_0_5","Goluri pauză 0.5"),("HT_TOTAL_1_5","Goluri pauză 1.5"),
("HT_BTTS","Ambele marchează în prima repriză"),("HT_FT","Pauză/final"),
("GOAL_FIRST","Prima echipă care marchează"),("GOAL_LAST","Ultima echipă care marchează"),
("EXACT_GOALS","Număr exact de goluri"),("GOAL_INTERVAL","Interval goluri"),
("CORNERS_TOTAL_7_5","Total cornere 7.5"),("CORNERS_TOTAL_8_5","Total cornere 8.5"),
("CORNERS_TOTAL_9_5","Total cornere 9.5"),("HOME_CORNERS","Cornere gazde"),
("AWAY_CORNERS","Cornere oaspeți"),("CORNERS_HT","Cornere prima repriză"),
("CARDS_TOTAL_2_5","Total cartonașe 2.5"),("CARDS_TOTAL_3_5","Total cartonașe 3.5"),
("HOME_CARDS","Cartonașe gazde"),("AWAY_CARDS","Cartonașe oaspeți"),
("RED_CARD","Cartonaș roșu în meci"),("PLAYER_TO_SCORE","Jucător marchează"),
("PLAYER_SHOTS","Șuturi jucător"),("PLAYER_SHOTS_ON_TARGET","Șuturi pe poartă jucător"),
("PLAYER_ASSISTS","Jucător oferă assist"),("PLAYER_CARDS","Jucător primește cartonaș"),
("OFFSIDES_TOTAL","Total ofsaiduri"),("SAVES_TOTAL","Total parade portari"),
("PENALTY_AWARDED","Penalty acordat"),("WIN_TO_NIL","Victorie fără gol primit")
]

def api(path, params):
    if not KEY: return {}
    q=urllib.parse.urlencode({k:v for k,v in params.items() if v is not None})
    req=urllib.request.Request(BASE+path+"?"+q,headers={"x-apisports-key":KEY,"User-Agent":UA})
    with urllib.request.urlopen(req,timeout=22) as r: return json.loads(r.read().decode("utf-8"))

def n(v):
    try: return float(v)
    except Exception: return None

def recent_form(team, results, limit=10):
    rows=[]
    for r in results:
        if r.get("home")==team or r.get("away")==team:
            hg=n(r.get("homeGoals")); ag=n(r.get("awayGoals"))
            if hg is None or ag is None: continue
            home=r.get("home")==team
            gf,ga=(hg,ag) if home else (ag,hg)
            rows.append((r.get("date",""),gf,ga,r))
    rows.sort(key=lambda x:x[0],reverse=True); rows=rows[:limit]
    if not rows: return {"matches":0,"status":"date insuficiente"}
    w=sum(1 for _,gf,ga,_ in rows if gf>ga); d=sum(1 for _,gf,ga,_ in rows if gf==ga)
    return {"matches":len(rows),"wins":w,"draws":d,"losses":len(rows)-w-d,
      "goalsFor":sum(x[1] for x in rows),"goalsAgainst":sum(x[2] for x in rows),
      "avgGoalsFor":round(sum(x[1] for x in rows)/len(rows),2),
      "avgGoalsAgainst":round(sum(x[2] for x in rows)/len(rows),2),
      "cleanSheets":sum(1 for x in rows if x[2]==0),
      "scoredIn":sum(1 for x in rows if x[1]>0),
      "over15":sum(1 for x in rows if x[1]+x[2]>1),
      "over25":sum(1 for x in rows if x[1]+x[2]>2),
      "btts":sum(1 for x in rows if x[1]>0 and x[2]>0),
      "lastMatches":[{"date":x[0],"gf":int(x[1]),"ga":int(x[2])} for x in rows]}

def h2h_form(home,away,results,limit=8):
    rows=[r for r in results if {r.get("home"),r.get("away")}=={home,away} and n(r.get("homeGoals")) is not None and n(r.get("awayGoals")) is not None]
    rows.sort(key=lambda x:x.get("date",""),reverse=True); rows=rows[:limit]
    if not rows: return {"matches":0,"status":"fără istoric direct disponibil"}
    return {"matches":len(rows),"homeWins":sum(1 for r in rows if r["home"]==home and n(r.get("homeGoals"))>n(r.get("awayGoals"))),
      "draws":sum(1 for r in rows if n(r.get("homeGoals"))==n(r.get("awayGoals"))),
      "awayWins":sum(1 for r in rows if r["home"]==away and n(r.get("homeGoals"))>n(r.get("awayGoals"))),
      "goals":[{"date":r.get("date"),"home":r.get("home"),"away":r.get("away"),
                "score":str(r.get("homeGoals"))+"-"+str(r.get("awayGoals"))} for r in rows]}

def market_index(odds, fixture):
    found={}
    for o in odds:
        if (o.get("date")==fixture.get("date") and
            str(o.get("home","")).casefold()==str(fixture.get("home","")).casefold() and
            str(o.get("away","")).casefold()==str(fixture.get("away","")).casefold()):
            key=str(o.get("market","")).casefold()
            found.setdefault(key,[]).append(o)
    return found

def market_matches(code,name,selection):
    name=name.casefold(); selection=selection.casefold()
    combined=name+" "+selection
    if code=="1X2": return any(x in name for x in ("match winner","1x2","fulltime result","full time result"))
    if code=="DOUBLE_CHANCE": return "double chance" in name
    if code=="DRAW_NO_BET": return "draw no bet" in name
    if code=="ASIAN_HANDICAP": return "asian handicap" in name
    if code=="EUROPEAN_HANDICAP": return "european handicap" in name
    if code.startswith("TOTAL_GOALS_"):
        line=code.replace("TOTAL_GOALS_","").replace("_",".")
        return any(x in name for x in ("over/under","goals over","total goals")) and line in selection
    if code=="BTTS": return "both teams score" in name or "both teams to score" in name
    if code in ("HOME_GOALS","AWAY_GOALS"): return ("team total" in name or "team goals" in name) and (("home" in selection) if code=="HOME_GOALS" else ("away" in selection))
    if code.endswith("CLEAN_SHEET"): return "clean sheet" in name and (("home" in selection) if code.startswith("HOME") else ("away" in selection))
    if code=="HT_1X2": return ("half" in name or "1st half" in name or "first half" in name) and any(x in name for x in ("match winner","result","1x2"))
    if code=="HT_DOUBLE_CHANCE": return ("half" in name or "1st half" in name or "first half" in name) and "double chance" in name
    if code=="HT_BTTS": return ("half" in name or "1st half" in name or "first half" in name) and "both teams" in name
    if code.startswith("HT_TOTAL_"):
        line=code.replace("HT_TOTAL_","").replace("_",".")
        return ("half" in name or "1st half" in name or "first half" in name) and any(x in name for x in ("over/under","total goals")) and line in selection
    if code=="HT_FT": return "half time/full time" in name or "ht/ft" in name
    if code in ("GOAL_FIRST","GOAL_LAST"): return ("first goal" if code=="GOAL_FIRST" else "last goal") in name
    if code=="EXACT_GOALS": return "exact goals" in name or "total goals exact" in name
    if code=="GOAL_INTERVAL":
        return ("goal" in name or "total" in name) and any(x in name for x in ("range","interval","between")) or any(x in combined for x in ("1-3 goals","2-4 goals","2-5 goals","3-5 goals","1 to 3 goals","2 to 4 goals","2 to 5 goals","3 to 5 goals"))
    if code.startswith("CORNERS_TOTAL_"):
        line=code.replace("CORNERS_TOTAL_","").replace("_",".")
        return "corner" in name and any(x in name for x in ("over/under","total")) and line in selection
    if code in ("HOME_CORNERS","AWAY_CORNERS"): return "team corners" in name and (("home" in selection) if code=="HOME_CORNERS" else ("away" in selection))
    if code=="CORNERS_HT": return "corner" in name and ("half" in name or "1st half" in name)
    if code.startswith("CARDS_TOTAL_"):
        line=code.replace("CARDS_TOTAL_","").replace("_",".")
        return any(x in name for x in ("card","booking")) and any(x in name for x in ("over/under","total")) and line in selection
    if code in ("HOME_CARDS","AWAY_CARDS"): return ("team cards" in name or "team bookings" in name) and (("home" in selection) if code=="HOME_CARDS" else ("away" in selection))
    if code=="RED_CARD": return "red card" in name
    if code=="PLAYER_TO_SCORE": return "player" in name and any(x in name for x in ("score","goalscorer"))
    if code=="PLAYER_SHOTS": return "player" in name and "shot" in name and "target" not in name
    if code=="PLAYER_SHOTS_ON_TARGET": return "player" in name and ("shot on target" in name or "shots on target" in name)
    if code=="PLAYER_ASSISTS": return "player" in name and "assist" in name
    if code=="PLAYER_CARDS": return "player" in name and "card" in name
    if code=="OFFSIDES_TOTAL": return "offside" in name
    if code=="SAVES_TOTAL": return "save" in name and ("total" in name or "over/under" in name)
    if code=="PENALTY_AWARDED": return "penalty" in name and ("awarded" in name or "to be awarded" in name)
    if code=="WIN_TO_NIL": return "win to nil" in name
    return False

def match_markets(odds_map):
    flat=[(name,row) for name,rows in odds_map.items() for row in rows]
    out=[]
    for code,label in MARKETS:
        matches=[row for name,row in flat if market_matches(code,name,str(row.get("selection","")))]
        if matches:
            out.append({"code":code,"name":label,"status":"odds_available",
              "offers":[{"selection":x.get("selection"),"odds":x.get("odds"),
                         "bookmaker":x.get("bookmaker"),"source":x.get("source")} for x in matches[:30]]})
        else:
            out.append({"code":code,"name":label,"status":"not_found_in_current_free_feed","offers":[]})
    return out

def main():
    if not FEED.exists(): raise SystemExit("football-data.json missing")
    data=json.loads(FEED.read_text(encoding="utf-8"))
    fixtures=data.get("fixtures",[]); results=data.get("results",[]); odds=data.get("odds",[])
    # Attach a transparent 45-market checklist and historical form to every scheduled match.
    analyses={}
    for f in fixtures:
        home,away=f.get("home",""),f.get("away","")
        if not home or not away: continue
        analyses[str(f.get("date"))+"|"+home+"|"+away]={
          "teamForm":{"home":recent_form(home,results),"away":recent_form(away,results)},
          "headToHead":h2h_form(home,away,results),
          "markets":match_markets(market_index(odds,f)),
          "marketCount":len(MARKETS),"oddsAvailableMarkets":sum(1 for m in match_markets(market_index(odds,f)) if m["status"]=="odds_available"),
          "players":{"status":"waiting_for_provider_player_feed","items":[]},
          "injuries":{"status":"waiting_for_provider_injury_feed","items":[]},
          "updatedAt":datetime.datetime.now(datetime.timezone.utc).isoformat()
        }
    # Keep within the free API quota: at most 17 API calls per run (68/day on a 6-hour schedule).
    if KEY and fixtures:
        api_meta={"enabled":True,"calls":0,"teamStatsUpdated":0,"playerStatsUpdated":0,"injuryBatches":0}
        now=datetime.datetime.now(datetime.timezone.utc)
        slot=now.hour//6
        team_map={}
        for f in fixtures:
            for side in ("home","away"):
                tid=f.get(side+"TeamId")
                if tid:
                    team_map.setdefault(str(tid),{"id":tid,"league":f.get("leagueId"),"season":f.get("season"),
                      "team":f.get(side,""),"fixture":f})
        teams=list(team_map.values())
        if teams:
            start=(slot*5)%len(teams)
            chosen=[teams[(start+i)%len(teams)] for i in range(min(5,len(teams)))]
            for t in chosen:
                try:
                    if t.get("league") and t.get("season"):
                        res=api("/teams/statistics",{"league":t["league"],"season":t["season"],"team":t["id"]})
                        api_meta["calls"]+=1
                        obj=(res.get("response") or {})
                        for f in fixtures:
                            if str(f.get("homeTeamId"))==str(t["id"]): analyses[str(f["date"])+"|"+f["home"]+"|"+f["away"]]["teamForm"]["home"]["seasonStats"]=obj
                            if str(f.get("awayTeamId"))==str(t["id"]): analyses[str(f["date"])+"|"+f["home"]+"|"+f["away"]]["teamForm"]["away"]["seasonStats"]=obj
                        api_meta["teamStatsUpdated"]+=1
                except Exception as e: print("team stats unavailable",t["team"],str(e))
            # Player season statistics for the same rotating sample of teams.
            for t in chosen:
                try:
                    if t.get("season"):
                        res=api("/players",{"team":t["id"],"season":t["season"],"page":1})
                        api_meta["calls"]+=1
                        players=[]
                        for row in res.get("response",[]):
                            p=row.get("player",{}); st=row.get("statistics",[])
                            stat=st[0] if st else {}
                            players.append({"id":p.get("id"),"name":p.get("name"),"age":p.get("age"),
                              "nationality":p.get("nationality"),"position":(stat.get("games") or {}).get("position"),
                              "appearances":(stat.get("games") or {}).get("appearences"),
                              "minutes":(stat.get("games") or {}).get("minutes"),
                              "rating":(stat.get("games") or {}).get("rating"),
                              "goals":(stat.get("goals") or {}).get("total"),
                              "assists":(stat.get("goals") or {}).get("assists"),
                              "shots":(stat.get("shots") or {}).get("total"),
                              "shotsOnTarget":(stat.get("shots") or {}).get("on"),
                              "cardsYellow":(stat.get("cards") or {}).get("yellow"),
                              "cardsRed":(stat.get("cards") or {}).get("red")})
                        for f in fixtures:
                            for side in ("home","away"):
                                if str(f.get(side+"TeamId"))==str(t["id"]):
                                    analyses[str(f["date"])+"|"+f["home"]+"|"+f["away"]]["players"][side]={"status":"season_stats","team":t["team"],"items":players}
                        api_meta["playerStatsUpdated"]+=1
                except Exception as e: print("player stats unavailable",t["team"],str(e))
        # Recent individual form: last two completed matches for two rotating teams.
        recent_by_team={}
        recent_fixture_ids=[]
        for t in chosen[:2]:
            try:
                res=api("/fixtures",{"team":t["id"],"last":5})
                api_meta["calls"]+=1
                for row in (res.get("response") or [])[-2:]:
                    fx=row.get("fixture",{})
                    if fx.get("id") and fx.get("status",{}).get("short") in ("FT","AET","PEN"):
                        recent_fixture_ids.append((fx.get("id"),t["id"]))
            except Exception as e: print("recent fixtures unavailable",t["team"],str(e))
        unique_ids=list(dict.fromkeys(x[0] for x in recent_fixture_ids))[:4]
        for fixture_id in unique_ids:
            try:
                res=api("/fixtures/players",{"fixture":fixture_id})
                api_meta["calls"]+=1
                for teamrow in (res.get("response") or []):
                    tid=str((teamrow.get("team") or {}).get("id"))
                    for prow in teamrow.get("players",[]):
                        p=prow.get("player",{}); stats={}
                        for item in (prow.get("statistics") or [{}])[0].get("games",{}).items():
                            stats[item[0]]=item[1]
                        raw=(prow.get("statistics") or [{}])[0]
                        def val(section,key):
                            return (raw.get(section) or {}).get(key)
                        recent_by_team.setdefault(tid,{}).setdefault(str(p.get("id")),{
                          "id":p.get("id"),"name":p.get("name"),"matches":[]})["matches"].append({
                          "fixtureId":fixture_id,"minutes":(raw.get("games") or {}).get("minutes"),
                          "rating":(raw.get("games") or {}).get("rating"),
                          "goals":val("goals","total"),"assists":val("goals","assists"),
                          "shots":val("shots","total"),"shotsOnTarget":val("shots","on"),
                          "passes":val("passes","total"),"tackles":val("tackles","total"),
                          "yellow":val("cards","yellow"),"red":val("cards","red")})
            except Exception as e: print("recent player match stats unavailable",fixture_id,str(e))
        for f in fixtures:
            key=str(f["date"])+"|"+f["home"]+"|"+f["away"]
            for side in ("home","away"):
                tid=str(f.get(side+"TeamId") or "")
                if tid in recent_by_team:
                    target=analyses[key]["players"].setdefault(side,{"status":"recent_match_performance","items":[]})
                    target["recentItems"]=list(recent_by_team[tid].values())
                    target["recentStatus"]="last_two_completed_matches"
        # Injury/suspension feed supports batching up to 20 fixture IDs.
        ids=[str(f.get("fixtureId")) for f in fixtures if f.get("fixtureId")]
        if ids:
            try:
                res=api("/injuries",{"ids":"-".join(ids[:20])})
                api_meta["calls"]+=1; api_meta["injuryBatches"]+=1
                for item in res.get("response",[]):
                    fx=item.get("fixture",{}); team=item.get("team",{}); player=item.get("player",{})
                    for f in fixtures:
                        if str(f.get("fixtureId"))==str(fx.get("id")):
                            key=str(f["date"])+"|"+f["home"]+"|"+f["away"]
                            analyses[key]["injuries"]["status"]="provider_data"
                            analyses[key]["injuries"]["items"].append({"team":team.get("name"),
                              "player":player.get("name"),"type":player.get("type"),"reason":player.get("reason")})
            except Exception as e: print("injury batch unavailable",str(e))
        data["apiFootballIntelligence"]=api_meta
    else:
        data["apiFootballIntelligence"]={"enabled":False,"note":"Configurează API_FOOTBALL_KEY în GitHub Secrets pentru date despre jucători, statistici și indisponibilități."}
    data["matchIntelligence"]=analyses
    data["marketCatalog"]=[{"code":c,"name":name} for c,name in MARKETS]
    data["intelligenceUpdatedAt"]=datetime.datetime.now(datetime.timezone.utc).isoformat()
    FEED.write_text(json.dumps(data,ensure_ascii=False,separators=(",",":")),encoding="utf-8")
    print("Match intelligence:",len(analyses),"matches;",len(MARKETS),"markets per match; API calls:",data.get("apiFootballIntelligence",{}).get("calls",0))
if __name__=="__main__": main()
