# Matei AI

Asistent Android independent, cu motorul conversațional preluat din AI HUB FOTBAL.

## Funcții
- Groq Chat Completions, modelul `openai/gpt-oss-20b`
- Căutare web prin instrumentul `browser_search`
- Istoric conversațional păstrat pe durata sesiunii
- Dictare în română și răspuns vocal în română, cu tonalitate masculină
- Mod de conversație vocală care reia ascultarea după răspuns
- Cheia Groq introdusă în aplicație și salvată local pe telefon
- Serviciu Android cu notificare persistentă

## Configurare
1. Instalează APK-ul.
2. Introdu cheia Groq API în aplicație (începe cu `gsk_`).
3. Apasă „Salvează cheia pe telefon”.
4. Apasă „Testează Groq + internet” pentru a verifica și căutarea web.
5. Activează conversația vocală.

Cheia API nu este inclusă în cod și nu este publicată în repository. Căutarea web se execută prin browser_search, în cererile trimise către Groq.

Notă: funcționarea în fundal și microfonul continuu sunt supuse restricțiilor Android și optimizării bateriei. Conversația vocală se reia automat cât timp aplicația rămâne activă și Android permite recunoașterea vocală.
