# AI HUB FOTBAL — ramura AI-Hub

Proiect separat de la zero pe ramura `AI-Hub`. Nu modifica ramura `main` și nu folosește robotul sau generatorul vechi.

## Scanare și surse
- Open Matchday: program, rezultate și statistici istorice din CSV public, fără cheie API.
- API-Football: program, cote premeci disponibile, statistici, predicții și date despre echipe, dacă este configurată cheia gratuită.
- TheRundown V2: cote premeci și piețe soccer acoperite de planul gratuit, cu întârzierea și limitele planului.
- Sursele sunt combinate și deduplicate. Cotele sunt păstrate împreună cu furnizorul și selecția; datele indisponibile nu sunt inventate.

## Chei opționale
În GitHub: Settings -> Secrets and variables -> Actions -> New repository secret.
- `API_FOOTBALL_KEY` (sau `APISPORTS_KEY`)
- `THERUNDOWN_API_KEY`

Cheile nu se introduc în aplicație și nu se comit în repository. Dacă lipsesc, scanarea rulează numai cu sursa CSV publică.

## Bilet AI zilnic
Motorul scanează meciurile de azi și următoarele 7 zile. Construiește un bilet numai din selecții cu cote reale și probabilități implicite estimate din piață. Alege cel mult o selecție per meci și nu completează artificial biletul: dacă nu există minimum 12 selecții verificabile, afișează că nu există bilet eligibil. Ținta este 12–15 selecții.

Probabilitatea combinată este produsul estimărilor individuale și este doar orientativă: selecțiile pot fi corelate, iar marja bookmakerului și calitatea sursei afectează estimarea. Nu există bilet sigur, 99% garantat sau profit garantat.

## Învățare
Workflow-ul zilnic salvează snapshot-uri, biletul și istoricul. Rezultatele se evaluează numai când pot fi asociate fără ambiguitate cu meciul și piața. Predicțiile și rezultatele nu se rescriu retroactiv. Calibrarea statistică serioasă necesită un volum suficient de predicții soluționate; în prezent acest motor colectează și păstrează datele, nu pretinde că este deja un model ML perfect.

## Automatizare
- Workflow: `.github/workflows/daily-data.yml`
- Program zilnic: 03:17 UTC
- Pornire manuală: GitHub Actions -> Daily AI football scan and learning -> Run workflow
- APK: `.github/workflows/android-apk.yml`, artifact `AI-HUB-FOTBAL-APK`

## Surse și limite
Planurile gratuite au limite de cereri, ligi, piețe, case și întârzieri. TheRundown Free include pre-match moneylines, spreads și totals de la trei surse, cu întârziere de 5 minute și limită de date; API-Football Free are 100 cereri/zi. Disponibilitatea reală diferă în funcție de competiție și meci. Datele publice despre volumul real al pariurilor nu sunt oferite uniform, deci popularitatea nu este inventată.


Build Android: workflowul APK se declanșează la actualizările ramurii AI-Hub.
