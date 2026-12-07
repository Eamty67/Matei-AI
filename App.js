import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import AsyncStorage from '@react-native-async-storage/async-storage';
import * as Speech from 'expo-speech';
import { ExpoSpeechRecognitionModule, useSpeechRecognitionEvent } from 'expo-speech-recognition';
import {
  ActivityIndicator, Alert, SafeAreaView, ScrollView, StatusBar, StyleSheet,
  Text, TextInput, TouchableOpacity, View, RefreshControl
} from 'react-native';

const FEED_URL = 'https://raw.githubusercontent.com/Eamty67/RobotFotbal/AI-Hub/data/football-data.json';
const KEY_STORE = 'aihub.apifootball.key.v1';
const LEARNING_STORE = 'matei.learning.conversations.v1';
const C = {
  bg:'#07111F', panel:'#101E31', panel2:'#172A43', line:'#29415E',
  text:'#F4F7FC', muted:'#9CB0C9', cyan:'#5AD8E8', blue:'#6BAEFF',
  green:'#45D6A0', yellow:'#FFD078', red:'#FF7888', purple:'#B7A0FF'
};
const TABS = [
  ['home','Prezentare'],['matches','Meciuri'],['analysis','Analiză'],['atena','Atena'],['tickets','Bilete'],['history','Istoric'],['settings','Setări']
];
const todayISO = () => {
  const d = new Date();
  return d.getFullYear()+'-'+String(d.getMonth()+1).padStart(2,'0')+'-'+String(d.getDate()).padStart(2,'0');
};
const dateText = value => {
  if (!value) return 'Dată necunoscută';
  const d = new Date(value+'T12:00:00');
  return Number.isNaN(d.getTime()) ? value : d.toLocaleDateString('ro-RO',{weekday:'short',day:'2-digit',month:'short'});
};
const clean = v => String(v ?? '').trim();
const unique = xs => [...new Map(xs.map(x => [String(x.fixtureId || [x.date,x.home,x.away].join('|')),x])).values()];

function Button({title,onPress,kind='primary',small=false,disabled=false}) {
  return <TouchableOpacity disabled={disabled} onPress={onPress} activeOpacity={0.8}
    style={[s.button,kind==='secondary'&&s.buttonSecondary,kind==='ghost'&&s.buttonGhost,small&&s.buttonSmall,disabled&&{opacity:0.45}]}>
    <Text style={[s.buttonText,kind!=='primary'&&{color:C.text},small&&{fontSize:12}]}>{title}</Text>
  </TouchableOpacity>;
}
function Tag({children,color=C.cyan}) {
  return <View style={[s.tag,{borderColor:color+'66',backgroundColor:color+'18'}]}><Text style={{color,fontSize:10,fontWeight:'800'}}>{children}</Text></View>;
}
function Panel({children,style}) { return <View style={[s.panel,style]}>{children}</View>; }
function Heading({children,right}) {
  return <View style={s.heading}><Text style={s.h2}>{children}</Text>{right||null}</View>;
}
function MatchCard({match,onPress,selected}) {
  return <TouchableOpacity onPress={onPress} activeOpacity={0.82} style={[s.matchCard,selected&&{borderColor:C.cyan}]}>
    <View style={s.matchMeta}><Text style={s.muted}>{dateText(match.date)} · {match.time || 'ora TBA'}</Text><Text style={s.comp}>{match.competition || 'Competiție'}</Text></View>
    <Text style={s.team}>{match.home || 'Gazde'}</Text>
    <Text style={s.vs}>VS</Text>
    <Text style={s.team}>{match.away || 'Oaspeți'}</Text>
    <View style={s.matchBottom}><Text style={s.muted}>Sursă: {match.source || 'necunoscută'}</Text><Text style={{color:C.cyan,fontWeight:'800'}}>DETALII ›</Text></View>
  </TouchableOpacity>;
}

export default function App() {
  const [tab,setTab] = useState('home');
  const [feed,setFeed] = useState(null);
  const [fixtures,setFixtures] = useState([]);
  const [apiKey,setApiKey] = useState('');
  const [keyDraft,setKeyDraft] = useState('');
  const [apiStatus,setApiStatus] = useState('Cheia API nu este configurată');
  const [busy,setBusy] = useState(false);
  const [refreshing,setRefreshing] = useState(false);
  const [selected,setSelected] = useState(null);
  const [odds,setOdds] = useState([]);
  const [oddsStatus,setOddsStatus] = useState('Selectează un meci pentru a verifica piețele disponibile.');
  const [search,setSearch] = useState('');
  const [tickets,setTickets] = useState([]);
  const [history,setHistory] = useState([]);
  const requestId = useRef(0);
  const [geminiKey,setGeminiKey] = useState('');
  const [geminiDraft,setGeminiDraft] = useState('');
  const [geminiTestBusy,setGeminiTestBusy] = useState(false);
  const [geminiTestStatus,setGeminiTestStatus] = useState('Gemini este păstrat ca variantă veche.');
  const [groqKey,setGroqKey] = useState('');
  const [groqDraft,setGroqDraft] = useState('');
  const [groqTestBusy,setGroqTestBusy] = useState(false);
  const [groqTestStatus,setGroqTestStatus] = useState('Adaugă cheia Groq și testează conexiunea.');
  const [atenaMessages,setAtenaMessages] = useState([{role:'model',text:'Salut! Sunt Atena. Activează conversația vocală și vorbește cu mine în română.'}]);
  const [atenaListening,setAtenaListening] = useState(false);
  const [atenaBusy,setAtenaBusy] = useState(false);
  const [atenaActive,setAtenaActive] = useState(false);
  const [atenaStatus,setAtenaStatus] = useState('Introdu cheia Groq în Setări, apoi activează conversația vocală.');
  const atenaActiveRef = useRef(false);
  const atenaBusyRef = useRef(false);
  const atenaRestartRef = useRef(null);
  const atenaHistoryRef = useRef([]);
  const atenaSpeechRunRef = useRef(0);
  const [learningCount,setLearningCount] = useState(0);
  const [speakerOverride,setSpeakerOverride] = useState(null); // null = automat 22:00-07:00
  const [clockNow,setClockNow] = useState(new Date());
  const isNightQuiet = speakerOverride===null ? (clockNow.getHours()>=22 || clockNow.getHours()<7) : speakerOverride;

  useEffect(()=>{
    const timer=setInterval(()=>setClockNow(new Date()),30000);
    return ()=>clearInterval(timer);
  },[]);

  useSpeechRecognitionEvent('start',()=>{setAtenaListening(true);setAtenaStatus('Te ascult…');});
  useSpeechRecognitionEvent('end',()=>{
    setAtenaListening(false);
    if(atenaActiveRef.current && !atenaBusyRef.current){
      clearTimeout(atenaRestartRef.current);
      atenaRestartRef.current=setTimeout(()=>startAtenaRecognition(),650);
    }
  });
  useSpeechRecognitionEvent('result',event=>{
    const result=event.results?.[0]?.transcript?.trim();
    if(result && event.isFinal && !atenaBusyRef.current) askAtena(result);
  });
  useSpeechRecognitionEvent('error',event=>{
    setAtenaListening(false);
    if(event.error==='no-speech' || event.error==='speech-timeout'){
      if(atenaActiveRef.current && !atenaBusyRef.current){clearTimeout(atenaRestartRef.current);atenaRestartRef.current=setTimeout(()=>startAtenaRecognition(),700);}
    } else {
      setAtenaStatus('Microfon: '+(event.message||event.error||'eroare necunoscută'));
    }
  });

  const loadFeed = useCallback(async () => {
    setBusy(true);
    try {
      const response = await fetch(FEED_URL,{headers:{'Cache-Control':'no-cache'}});
      if (!response.ok) throw new Error('Feed indisponibil ('+response.status+')');
      const data = await response.json();
      const list = Array.isArray(data.fixtures) ? data.fixtures : [];
      setFeed(data);
      setFixtures(unique(list).sort((a,b)=>(a.date||'').localeCompare(b.date||'')||(a.time||'').localeCompare(b.time||'')));
    } catch (e) {
      setApiStatus('Nu s-au putut încărca datele publice: '+e.message);
    } finally { setBusy(false); setRefreshing(false); }
  },[]);

  useEffect(() => {
    let alive = true;
    (async () => {
      try {
        const [key,savedTickets,savedHistory,savedGeminiKey,savedGroqKey,savedLearning] = await Promise.all([
          AsyncStorage.getItem(KEY_STORE),AsyncStorage.getItem('aihub.tickets.v1'),AsyncStorage.getItem('aihub.history.v1'),AsyncStorage.getItem('aihub.gemini.key.v1'),AsyncStorage.getItem('aihub.groq.key.v1'),AsyncStorage.getItem(LEARNING_STORE)
        ]);
        if (!alive) return;
        if (key) { setApiKey(key); setKeyDraft(key); setApiStatus('Cheie salvată pe acest telefon'); }
        if (savedTickets) setTickets(JSON.parse(savedTickets));
        if (savedHistory) setHistory(JSON.parse(savedHistory));
        if (savedGeminiKey) {setGeminiKey(savedGeminiKey);setGeminiDraft(savedGeminiKey);}
        if (savedGroqKey) {setGroqKey(savedGroqKey);setGroqDraft(savedGroqKey);setAtenaStatus('Groq este configurat. Activează conversația vocală.');}
        if (savedLearning) { try { const memory=JSON.parse(savedLearning); if(Array.isArray(memory)){atenaHistoryRef.current=memory.slice(-40);setLearningCount(Math.floor(atenaHistoryRef.current.length/2));} } catch (_) {} }
      } catch (_) {}
      if (alive) loadFeed();
    })();
    return () => { alive=false; };
  },[loadFeed]);

  const today = todayISO();
  const todays = useMemo(()=>fixtures.filter(x=>x.date===today),[fixtures,today]);
  const nextDays = useMemo(()=>{const end=new Date(today+'T12:00:00');end.setDate(end.getDate()+7);const endISO=end.getFullYear()+'-'+String(end.getMonth()+1).padStart(2,'0')+'-'+String(end.getDate()).padStart(2,'0');return fixtures.filter(x=>x.date>=today&&x.date<=endISO);},[fixtures,today]);
  const filtered = useMemo(()=>{
    const q=search.toLowerCase();
    return nextDays.filter(x=>!q || [x.home,x.away,x.competition].some(v=>clean(v).toLowerCase().includes(q)));
  },[nextDays,search]);

  const saveKey = async () => {
    const value=keyDraft.trim();
    if (!value) {
      await AsyncStorage.removeItem(KEY_STORE);
      setApiKey(''); setApiStatus('Cheia API a fost ștearsă de pe acest telefon');
      return;
    }
    await AsyncStorage.setItem(KEY_STORE,value);
    setApiKey(value); setApiStatus('Cheie salvată local. Apasă „Testează API”.');
    Alert.alert('Salvat','Cheia este stocată local pe acest telefon și va fi folosită de aplicație.');
  };

  const saveGeminiKey = async () => {
    const value=geminiDraft.trim().replace(/^Bearer\s+/i,'').replace(/^['\"]|['\"]$/g,'').trim();
    if(!value){await AsyncStorage.removeItem('aihub.gemini.key.v1');setGeminiKey('');setAtenaStatus('Cheia Gemini a fost ștearsă.');return;}
    await AsyncStorage.setItem('aihub.gemini.key.v1',value);setGeminiKey(value);setAtenaStatus('Cheia Gemini salvată pe telefon. Apasă TESTEAZĂ GEMINI.');
    Alert.alert('Salvat','Cheia Gemini a fost salvată local pe acest telefon.');
  };
  const saveGroqKey = async () => {
    const value=groqDraft.trim().replace(/^Bearer\s+/i,'').replace(/^['"]|['"]$/g,'').trim();
    if(!value){await AsyncStorage.removeItem('aihub.groq.key.v1');setGroqKey('');setAtenaStatus('Cheia Groq a fost ștearsă.');return;}
    await AsyncStorage.setItem('aihub.groq.key.v1',value);setGroqKey(value);setAtenaStatus('Cheia Groq a fost salvată local. Apasă TESTEAZĂ GROQ.');
    Alert.alert('Salvat','Cheia Groq a fost salvată local pe acest telefon.');
  };
  const askAtena = async raw => {
    const question=clean(raw);
    if(!question || atenaBusyRef.current)return;
    if(!groqKey){setAtenaStatus('Lipsește cheia Groq. Adaug-o în Setări.');return;}
    atenaBusyRef.current=true;setAtenaBusy(true);setAtenaStatus('Atena caută și pregătește răspunsul…');
    setAtenaMessages(prev=>[...prev.slice(-18),{role:'user',text:question}]);
    try{ExpoSpeechRecognitionModule.stop();}catch(_){}
    try{
      const systemMessage={role:'system',content:'Ești Atena, asistentul vocal personal al utilizatorului. Vorbești exclusiv în română, natural, direct și relevant pentru întrebarea exactă. Învață din conversațiile anterioare păstrate pe telefon: ține cont de preferințe, corecturi, formulări și lucruri deja stabilite; nu cere din nou informații pe care le ai în istoricul recent. Dacă utilizatorul corectează un răspuns sau o comandă, aplică acea corectură în răspunsurile următoare. Nu pretinde că ai modificat codul sau setările telefonului dacă nu ai executat efectiv acțiunea. Pentru o funcție nouă, o comandă necunoscută, o problemă tehnică sau o informație pe care nu o poți confirma, caută pe internet când este disponibil și explică pașii concreți; nu inventa. Nu schimba subiectul și nu răspunde cu text fără legătură. Pentru analiza unui meci: identifică întâi meciul cerut, verifică online prin browser_search forma recentă, poziția în clasament, ultimele rezultate, absențele disponibile, confruntările directe și cotele reale dacă sunt publicate; apoi oferă o analiză clară, argumentată și o concluzie prudentă. Dacă lipsește numele meciului sau datele nu pot fi verificate, cere o singură clarificare sau spune exact ce nu ai putut verifica; nu inventa. Răspunsurile sunt pentru voce: folosește numai propoziții normale, fără Markdown, fără liste, fără tabele, fără bare verticale, fără cratime decorative, fără marcaje de citare și fără adrese web. Nu rosti simboluri sau formatare. Răspunde întâi la cerere, apoi explică pe scurt.'};
      const recentHistory=atenaHistoryRef.current.slice(-12);
      const needsWebSearch=/\b(azi|astăzi|acum|vreme|meteo|prognoz|temperatur|plou|ninso|știri|noutăț|actual|ultim|live|curs valutar|preț|program tv|trafic|rezultat|clasament|meci|fotbal|cotă|cote|cum|caută|verifică|actualizează|adaugă|integrează|repară|nu merge|nu funcționează|nu știi|nu cunoști|ce este|ce poate|cum fac|cum repar|aplicație|android|whatsapp|youtube|telefon|setări|microfon|standby|blochează|deblochează|comandă)\b/i.test(question);
      const input=[systemMessage,...recentHistory,{role:'user',content:question}];
      if(needsWebSearch){
        input[input.length-1]={role:'user',content:'Caută pe internet și verifică informații actuale înainte să răspunzi la această întrebare. Dacă întrebarea este despre vreme, folosește locația Voluntari, Ilfov, România, dacă utilizatorul nu a precizat altă localitate. Întrebare: '+question};
      }
      const requestBody={
        model:needsWebSearch?'llama-3.3-70b-versatile':'openai/gpt-oss-20b',
        input,
        max_output_tokens:1200,
        ...(needsWebSearch?{tools:[{type:'browser_search'}],tool_choice:'required'}:{})
      };
      const sendGroqRequest=async body=>{
        const res=await fetch('https://api.groq.com/openai/v1/responses',{
          method:'POST',
          headers:{'Content-Type':'application/json','Authorization':'Bearer '+groqKey.trim()},
          body:JSON.stringify(body)
        });
        const json=await res.json();
        return {res,json};
      };
      let {res:response,json:data}=await sendGroqRequest(requestBody);
      if(!response.ok)throw new Error(data.error?.message||('Eroare Groq HTTP '+response.status));
      const answer=String(data.output_text||(data.output||[]).filter(item=>item.type==='message'&&item.role==='assistant').flatMap(item=>item.content||[]).filter(part=>part.type==='output_text'&&part.text).map(part=>part.text).join('\\n')||'').trim();
      if(!answer)throw new Error('Groq nu a returnat un răspuns text. Verifică limita API sau modelul disponibil.');
      const updatedLearning=[...atenaHistoryRef.current,{role:'user',content:question},{role:'assistant',content:answer}].slice(-40);
      atenaHistoryRef.current=updatedLearning;
      try { await AsyncStorage.setItem(LEARNING_STORE,JSON.stringify(updatedLearning)); setLearningCount(Math.floor(updatedLearning.length/2)); } catch (_) {}
      setAtenaMessages(prev=>[...prev.slice(-18),{role:'assistant',text:answer}]);
      setAtenaStatus('Răspuns primit de la Groq. Îți răspund vocal…');
      const spokenAnswer=answer.replace(/```[\s\S]*?```/g,' ').replace(/https?:\/\/\S+/g,' ').replace(/\[[0-9]+\]/g,' ').replace(/^\s*\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)+\|?\s*$/gm,' ').replace(/^\s{0,3}#{1,6}\s*/gm,'').replace(/^\s*[-*+]\s+/gm,'').replace(/^\s*\d+[.)]\s+/gm,'').replace(/\|/g,', ').replace(/[>*_`~]/g,'').replace(/\s*[-–—]{2,}\s*/g,' ').replace(/\s{2,}/g,' ').replace(/\s+([,.;:!?])/g,'$1').trim();
      Speech.stop();
      const speechRun=++atenaSpeechRunRef.current;let speechFinished=false;
      const finishAtenaSpeech=()=>{if(speechFinished||speechRun!==atenaSpeechRunRef.current)return;speechFinished=true;atenaBusyRef.current=false;setAtenaBusy(false);if(atenaActiveRef.current){clearTimeout(atenaRestartRef.current);atenaRestartRef.current=setTimeout(()=>startAtenaRecognition(),350);}else setAtenaStatus('Răspuns terminat.');};
      try{
        const voices=await Speech.getAvailableVoicesAsync();
        const romanianVoices=(voices||[]).filter(v=>String(v.language||'').toLowerCase().startsWith('ro'));
        const voiceInfo=(v)=>String((v.name||'')+' '+(v.identifier||'')).toLowerCase();
        const isFemaleVoice=(v)=>/female|feminin|femeie|woman|alina/i.test(voiceInfo(v))||String(v.gender||'').toLowerCase()==='female';
        const maleVoice=romanianVoices.find(v=>String(v.gender||'').toLowerCase()==='male'&&!isFemaleVoice(v))
          ||romanianVoices.find(v=>!isFemaleVoice(v)&&/(^|[^a-z])(male|masculin|bărbat|man)([^a-z]|$)|emil|andrei/i.test(voiceInfo(v)));
        if(maleVoice?.identifier){
          if(isNightQuiet){setAtenaStatus('Mod silențios activ. Microfonul și comenzile Atena rămân pornite.');finishAtenaSpeech();}
          else Speech.speak(spokenAnswer,{language:'ro-RO',voice:maleVoice.identifier,rate:1.0,pitch:1.0,onDone:finishAtenaSpeech,onStopped:finishAtenaSpeech,onError:finishAtenaSpeech});
        }else{
          setAtenaStatus('Nu am găsit o voce masculină română instalată. În Android, instalează vocea română masculină Emil/Andrei în Setări > Gestionare generală > Text transformat în vorbire, apoi redeschide Atena. Nu voi înlocui vocea lui Atena cu una feminină.');
          atenaBusyRef.current=false;setAtenaBusy(false);
          if(atenaActiveRef.current){clearTimeout(atenaRestartRef.current);atenaRestartRef.current=setTimeout(()=>startAtenaRecognition(),350);}
        }
      }catch(e){
        setAtenaStatus('Eroare la inițializarea vocii românești: '+String(e.message||e));
        atenaBusyRef.current=false;setAtenaBusy(false);
        if(atenaActiveRef.current){clearTimeout(atenaRestartRef.current);atenaRestartRef.current=setTimeout(()=>startAtenaRecognition(),350);}
      }
    }catch(e){
      const message=String(e.message||e);setAtenaStatus('Eroare Groq: '+message);
      setAtenaMessages(prev=>[...prev.slice(-18),{role:'assistant',text:'Nu am putut răspunde: '+message}]);
      atenaBusyRef.current=false;setAtenaBusy(false);if(atenaActiveRef.current)startAtenaRecognition();
    }
  };
  const interruptAtenaSpeech = () => {
    atenaSpeechRunRef.current++;
    try { Speech.stop(); } catch (_) {}
    atenaBusyRef.current=false;
    setAtenaBusy(false);
    if(atenaActiveRef.current){
      setAtenaStatus('Te ascult…');
      clearTimeout(atenaRestartRef.current);
      atenaRestartRef.current=setTimeout(()=>startAtenaRecognition(),350);
    } else {
      setAtenaStatus('Răspunsul vocal a fost oprit.');
    }
  };
  const startAtenaRecognition = () => {
    if(!atenaActiveRef.current||atenaBusyRef.current)return;
    try{ExpoSpeechRecognitionModule.start({lang:'ro-RO',interimResults:true,continuous:true,maxAlternatives:1,addsPunctuation:true});}
    catch(e){setAtenaStatus('Nu pot porni microfonul: '+e.message);}
  };
  const toggleAtena = async () => {
    if(atenaActiveRef.current){atenaActiveRef.current=false;setAtenaActive(false);clearTimeout(atenaRestartRef.current);ExpoSpeechRecognitionModule.stop();Speech.stop();setAtenaListening(false);setAtenaStatus('Conversația vocală a fost oprită.');return;}
    if(!groqKey){setAtenaStatus('Adaugă mai întâi cheia Groq în Setări.');setTab('settings');return;}
    try{
      const permission=await ExpoSpeechRecognitionModule.requestPermissionsAsync();
      if(!permission.granted){setAtenaStatus('Permite accesul la microfon și recunoașterea vocală în Android.');return;}
      atenaActiveRef.current=true;setAtenaActive(true);setAtenaStatus('Atena este activă. Vorbește natural.');startAtenaRecognition();
    }catch(e){atenaActiveRef.current=false;setAtenaActive(false);setAtenaStatus('Eroare microfon: '+e.message);}
  };
  const testGroq = async () => {
    const key=(groqDraft||groqKey).trim().replace(/^Bearer\s+/i,'').replace(/^['"]|['"]$/g,'').trim();
    if(!key){setGroqTestStatus('Introdu cheia Groq înainte de test.');Alert.alert('Lipsește cheia','Introdu cheia Groq în câmp.');return;}
    setGroqTestBusy(true);setGroqTestStatus('Se verifică cheia Groq și căutarea pe internet…');
    try{
      const response=await fetch('https://api.groq.com/openai/v1/responses',{
        method:'POST',headers:{'Content-Type':'application/json','Authorization':'Bearer '+key},
        body:JSON.stringify({model:'llama-3.3-70b-versatile',input:'Folosește obligatoriu browser_search pentru a căuta pe internet. Nu răspunde din memorie. Verifică data curentă și o informație recentă despre România. Răspunde în limba română, foarte scurt, și spune ce ai verificat.',tools:[{type:'browser_search'}],tool_choice:'required',max_output_tokens:500})
      });
      const data=await response.json();if(!response.ok)throw new Error(data.error?.message||('Eroare HTTP '+response.status));
      const answer=String(data.output_text||(data.output||[]).filter(item=>item.type==='message'&&item.role==='assistant').flatMap(item=>item.content||[]).filter(part=>part.type==='output_text'&&part.text).map(part=>part.text).join('\\n')||'').trim();if(!answer)throw new Error('Groq nu a returnat răspunsul după căutarea web.');
      await AsyncStorage.setItem('aihub.groq.key.v1',key);setGroqKey(key);setGroqDraft(key);
      setGroqTestStatus('CONECTATĂ: '+answer);setAtenaStatus('Groq este conectat. Activează conversația vocală.');
      Alert.alert('Groq conectat','Cheia este validă, iar testul cu browser_search a returnat un răspuns.');
    }catch(e){const message=String(e.message||e);setGroqTestStatus('TEST EȘUAT: '+message);Alert.alert('Conexiune Groq nereușită',message);}
    finally{setGroqTestBusy(false);}
  };
  const testGemini = async () => {
    const key=(geminiDraft||geminiKey).trim().replace(/^Bearer\s+/i,'').replace(/^['\"]|['\"]$/g,'').trim();
    if(!key){setGeminiTestStatus('Introdu cheia Gemini în câmp înainte de test.');Alert.alert('Lipsește cheia','Introdu cheia Gemini, apoi apasă Testează Gemini.');return;}
    setGeminiTestBusy(true);setGeminiTestStatus('Se verifică cheia și conexiunea Gemini…');
    try{
      const response=await fetch('https://generativelanguage.googleapis.com/v1beta/interactions',{
        method:'POST',
        headers:{'Content-Type':'application/json','x-goog-api-key':key},
        body:JSON.stringify({
          model:'gemini-3.5-flash-lite',
          input:'Folosește Google Search chiar acum pentru a verifica data curentă în România. Spune data găsită și confirmă că ai verificat online.',
          system_instruction:'Răspunde în limba română, foarte scurt. Pentru acest test trebuie să execuți efectiv Google Search, nu răspunde din memorie.',
          tools:[{type:'google_search'}],
          generation_config:{max_output_tokens:100}
        })
      });
      const data=await response.json();
      if(!response.ok)throw new Error(data.error?.message||('Eroare HTTP '+response.status));
      const searchWasUsed=(data.steps||[]).some(step=>step.type==='google_search_call');
      if(!searchWasUsed)throw new Error('Cheia Gemini este validă, dar Google Search nu a fost executat. Verifică accesul la Grounding cu Google Search pentru proiect.');
      const answer=String(data.output_text||(data.steps||[])
        .filter(step=>step.type==='model_output')
        .flatMap(step=>Array.isArray(step.content)?step.content:[])
        .filter(part=>part.type==='text'&&part.text)
        .map(part=>part.text).join('')||'').trim();
      if(!answer)throw new Error('Google Search a fost executat, dar Gemini nu a returnat un răspuns text.');
      await AsyncStorage.setItem('aihub.gemini.key.v1',key);
      setGeminiKey(key);setGeminiDraft(key);
      setGeminiTestStatus('CONEXIUNE REUȘITĂ: '+answer);
      setAtenaStatus('Cheia Gemini este validă. Poți activa conversația vocală.');
      Alert.alert('Gemini conectat','Cheia este validă. Atena poate comunica.');
    }catch(e){
      const message=String(e.message||e);
      setGeminiTestStatus('TEST EȘUAT: '+message);
      Alert.alert('Conexiune Gemini nereușită',message);
    }finally{setGeminiTestBusy(false);}
  };

  const testApi = async () => {
    if (!apiKey) { Alert.alert('Lipsește cheia','Introdu cheia API-Football și apasă Salvează.'); return; }
    setBusy(true); setApiStatus('Se verifică legătura cu API-Football…');
    try {
      const url='https://v3.football.api-sports.io/status';
      const r=await fetch(url,{headers:{'x-apisports-key':apiKey}});
      const j=await r.json();
      if (!r.ok || j.errors && Object.keys(j.errors).length) throw new Error(JSON.stringify(j.errors));
      setApiStatus('API-Football conectat. Cereri rămase: '+(j.response?.requests?.current ?? '?')+' / '+(j.response?.requests?.limit_day ?? '?'));
    } catch(e) { setApiStatus('Test eșuat: '+e.message); }
    finally { setBusy(false); }
  };

  const loadOdds = async match => {
    setSelected(match); setOdds([]); setOddsStatus('Se caută cotele reale disponibile în feed…');
    const id=++requestId.current;
    const norm=v=>String(v||'').normalize('NFD').replace(/[\\u0300-\\u036f]/g,'').toLowerCase().replace(/[^a-z0-9]/g,'');
    const feedRows=(Array.isArray(feed?.odds)?feed.odds:[]).filter(o=>{
      if(match.eventId && o.eventId) return String(o.eventId)===String(match.eventId);
      return String(o.date||'').slice(0,10)===String(match.date||'').slice(0,10) &&
        norm(o.home)===norm(match.home) && norm(o.away)===norm(match.away);
    }).map(o=>({book:o.bookmaker||o.affiliate||'TheRundown',market:o.market||'Piață',selection:o.selection||'—',
      odd:Number(o.odds),source:o.source||'TheRundown'})).filter(o=>Number.isFinite(o.odd)&&o.odd>1);
    let rows=[...feedRows];
    let apiNote='';
    if(apiKey && match.fixtureId){
      try{
        const r=await fetch('https://v3.football.api-sports.io/odds?fixture='+encodeURIComponent(match.fixtureId),{headers:{'x-apisports-key':apiKey}});
        const j=await r.json();
        if(!r.ok || (j.errors && Object.keys(j.errors).length)) throw new Error(JSON.stringify(j.errors));
        (j.response||[]).forEach(item=>(item.bookmakers||[]).forEach(book=>(book.bets||[]).forEach(bet=>(bet.values||[]).forEach(v=>{
          const price=Number(v.odd);
          if(Number.isFinite(price)&&price>1) rows.push({book:book.name,market:bet.name,selection:v.value,odd:price,source:'API-Football'});
        }))));
      }catch(e){apiNote=' API-Football: '+e.message;}
    }
    if(id!==requestId.current) return;
    const uniqueRows=[...new Map(rows.map(o=>[[(o.source||''),(o.book||''),(o.market||''),(o.selection||''),o.odd].join('|'),o])).values()];
    setOdds(uniqueRows);
    if(uniqueRows.length){
      const intervalCount=uniqueRows.filter(o=>/range|interval|goluri între|total goals range/i.test(String(o.market)+' '+String(o.selection))).length;
      setOddsStatus('Cote reale preluate: '+uniqueRows.length+'. Surse: '+[...new Set(uniqueRows.map(o=>o.source))].join(', ')+'.'+(intervalCount?' Intervalele de goluri găsite: '+intervalCount+'.':'')+apiNote);
    }else{
      setOddsStatus('Nu există cote publicate pentru acest meci în feed-ul disponibil.'+(match.eventId?' Evenimentul TheRundown a fost identificat, dar nu are prețuri returnate.':'')+(!apiKey?' Pentru API-Football este necesară cheia proprie, dar feed-ul TheRundown a fost verificat.':'')+apiNote);
    }
    setTab('analysis');
  };

  const addManualPick = async row => {
    const item={id:String(Date.now()),match:selected.home+' – '+selected.away,market:row.market,selection:row.selection,odd:row.odd,status:'pending'};
    const updated=[...tickets,item];
    setTickets(updated);
    await AsyncStorage.setItem('aihub.tickets.v1',JSON.stringify(updated));
    Alert.alert('Selecție adăugată','Selecția a fost salvată în lista biletului manual.');
  };
  const setResult = async (id,status) => {
    const updated=tickets.map(x=>x.id===id?{...x,status}:x);
    setTickets(updated); await AsyncStorage.setItem('aihub.tickets.v1',JSON.stringify(updated));
    const h=[{date:new Date().toISOString(),...updated.find(x=>x.id===id)},...history];
    setHistory(h); await AsyncStorage.setItem('aihub.history.v1',JSON.stringify(h));
  };
  const clearTickets = () => Alert.alert('Șterge biletele?','Acțiunea șterge selecțiile salvate pe telefon.',[
    {text:'Anulează',style:'cancel'},{text:'Șterge',style:'destructive',onPress:async()=>{setTickets([]);await AsyncStorage.removeItem('aihub.tickets.v1');}}
  ]);

  const header = <View style={s.top}>
    <View><Text style={s.brand}>AI HUB <Text style={{color:C.cyan}}>FOTBAL</Text></Text><Text style={s.subbrand}>ANALIZĂ · DATE · PROBABILITĂȚI</Text></View>
    <Tag color={feed?'#45D6A0':C.yellow}>{feed?'DATE ÎNCĂRCATE':'DATE ÎN AȘTEPTARE'}</Tag>
  </View>;

  return <SafeAreaView style={s.safe}>
    <StatusBar barStyle="light-content" backgroundColor={C.bg}/>
    {header}
    <View style={s.tabs}>{TABS.map(([id,label])=><TouchableOpacity key={id} onPress={()=>setTab(id)} style={[s.tab,tab===id&&s.tabActive]}><Text style={[s.tabText,tab===id&&{color:C.cyan}]}>{label}</Text></TouchableOpacity>)}</View>
    <ScrollView style={s.scroll} contentContainerStyle={s.content} keyboardShouldPersistTaps="handled"
      refreshControl={<RefreshControl refreshing={refreshing} tintColor={C.cyan} onRefresh={()=>{setRefreshing(true);loadFeed();}}/>}>
      {tab==='home'&&<>
        <Panel style={s.hero}><Tag color={C.green}>CENTRU DE ANALIZĂ</Tag><Text style={s.heroTitle}>Fotbalul, explicat prin date.</Text><Text style={s.muted}>Meciuri reale, cote preluate din surse conectate și informații marcate clar după sursă. Fără cote inventate și fără promisiuni de câștig.</Text></Panel>
        <Panel><View style={s.row}><Button title={isNightQuiet?'🔇 DIFUZOR OPRIT':'🔊 DIFUZOR PORNIT'} kind={isNightQuiet?'secondary':'primary'} onPress={()=>{const next=speakerOverride===null?!((clockNow.getHours()>=22||clockNow.getHours()<7)):null;setSpeakerOverride(next);if(next===true||(next===null&&(clockNow.getHours()>=22||clockNow.getHours()<7)))Speech.stop();}}/><Button title="OPREȘTE VOCEA" kind="secondary" onPress={interruptAtenaSpeech}/></View><Text style={[s.muted,{textAlign:'center',marginTop:6}]}>{speakerOverride===null?'Program automat: 22:00–07:00. Microfonul și activarea vocală rămân pornite.':speakerOverride?'Silențios manual. Microfonul rămâne pornit.':'Sunet pornit manual. Apasă difuzorul pentru program automat.'}</Text></Panel>
        <View style={s.stats}>
          <Panel style={s.stat}><Text style={s.statValue}>{todays.length}</Text><Text style={s.muted}>Meciuri azi</Text></Panel>
          <Panel style={s.stat}><Text style={s.statValue}>{nextDays.length}</Text><Text style={s.muted}>În următoarele 7 zile</Text></Panel>
          <Panel style={s.stat}><Text style={s.statValue}>{odds.length}</Text><Text style={s.muted}>Cote preluate</Text></Panel>
        </View>
        <Heading right={<Button title="Vezi toate ›" kind="ghost" small onPress={()=>setTab('matches')}/>}>Meciuri de astăzi</Heading>
        {todays.slice(0,6).map((m,i)=><MatchCard key={m.fixtureId||i} match={m} onPress={()=>loadOdds(m)}/>)}
        {!todays.length&&<Panel><Text style={s.muted}>Nu există meciuri pentru astăzi în feed-ul disponibil.</Text></Panel>}
        <Heading>Surse și transparență</Heading>
        <Panel><Text style={s.body}>Feed public: {feed?.sources?.['Open Matchday']?.fixtures ?? 0} meciuri. API-Football: {feed?.sources?.['API-Football']?.enabled?'activat în colector':'neconfigurat în colector'}. Datele locale nu sunt prezentate ca informații live.</Text><Text style={s.muted}>Actualizat: {feed?.generatedAt ? new Date(feed.generatedAt).toLocaleString('ro-RO') : '—'}</Text></Panel>
      </>}
      {tab==='matches'&&<>
        <Heading>Meciuri · astăzi + 7 zile</Heading>
        <TextInput value={search} onChangeText={setSearch} placeholder="Caută echipă sau competiție…" placeholderTextColor={C.muted} style={s.input}/>
        <Text style={s.muted}>Atinge un meci pentru analiză și verificarea cotelor disponibile.</Text>
        {filtered.map((m,i)=><MatchCard key={m.fixtureId||i} match={m} onPress={()=>loadOdds(m)} selected={selected===m}/>)}
        {!filtered.length&&<Panel><Text style={s.muted}>Nu există rezultate pentru căutarea introdusă.</Text></Panel>}
      </>}
      {tab==='analysis'&&<>
        <Heading>Analiză meci</Heading>
        {selected?<Panel>
          <Tag color={C.cyan}>{selected.competition||'Competiție'}</Tag>
          <Text style={s.heroTitle}>{selected.home} – {selected.away}</Text>
          <Text style={s.muted}>{dateText(selected.date)} · {selected.time||'ora TBA'}</Text>
          <View style={s.separator}/>
          <Text style={s.sectionLabel}>PIEȚE ȘI COTE REALE</Text>
          <Text style={s.body}>{oddsStatus}</Text>
          {odds.slice(0,100).map((o,i)=><View key={i} style={s.oddRow}>
            <View style={{flex:1}}><Text style={s.body}>{o.market}</Text><Text style={s.muted}>{o.selection} · {o.book}</Text></View>
            <Text style={s.odd}>{o.odd??'—'}</Text>
            {o.odd&&<Button title="+" small kind="secondary" onPress={()=>addManualPick(o)}/>}
          </View>)}
          <View style={s.separator}/>
          <Text style={s.sectionLabel}>INTERVALE DE GOLURI</Text>
          {((feed?.matchIntelligence?.[String(selected.date)+'|'+selected.home+'|'+selected.away]?.markets)||[]).filter(m=>m.code==='GOAL_INTERVAL').map((m,i)=><View key={'gi'+i}>
            <Text style={s.body}>{m.name}: {m.status==='odds_available'?'cote disponibile':'nu există cote publicate pentru acest meci'}</Text>
            {(m.offers||[]).map((offer,k)=><Text key={k} style={s.muted}>{offer.selection} · cotă {offer.odds??'—'} · {offer.bookmaker||offer.source||'sursă'}</Text>)}
          </View>)}
          {!(feed?.matchIntelligence?.[String(selected.date)+'|'+selected.home+'|'+selected.away]?.markets||[]).some(m=>m.code==='GOAL_INTERVAL')&&<Text style={s.muted}>Intervalele de goluri sunt urmărite separat. Vor apărea aici numai dacă furnizorul publică efectiv selecțiile și cotele.</Text>}
          <Text style={s.muted}>Număr piețe/variante returnate: {odds.length}. Sunt afișate numai cotele reale primite de la furnizor; lipsurile rămân marcate ca indisponibile.</Text>
        </Panel>:<Panel><Text style={s.body}>Selectează un meci din fila Meciuri. Aplicația va cere cotele furnizorului conectat, dacă există ID și acoperire.</Text></Panel>}
      </>}
      {tab==='atena'&&<>
        <Panel style={s.hero}><Tag color={atenaActive?C.green:C.cyan}>ASISTENT VOCAL GROQ</Tag><Text style={s.heroTitle}>Vorbește cu Atena</Text><Text style={s.muted}>Conversație vocală în română, cu răspunsuri Groq și căutare web pentru întrebări actuale, probleme tehnice și funcții noi. Atena păstrează local contextul conversațiilor pentru a ține cont de preferințele și corecturile tale.</Text></Panel>
        <Panel><Tag color={C.purple}>ÎNVĂȚARE CONTINUĂ</Tag><Text style={s.body}>Memorie locală: {learningCount} conversații învățate. Atena folosește istoricul recent pentru a adapta răspunsurile și a nu repeta aceleași întrebări. Datele rămân pe telefon.</Text></Panel>
        <Panel>
          <Tag color={C.green}>CONECTARE GROQ · CHEIE API</Tag>
          <Text style={s.body}>Introdu aici cheia Groq (începe cu gsk_). Se salvează numai pe acest telefon.</Text>
          <TextInput value={groqDraft} onChangeText={setGroqDraft} placeholder="Introdu cheia Groq API (gsk_...)" placeholderTextColor={C.muted} secureTextEntry autoCapitalize="none" autoCorrect={false} style={s.input}/>
          <View style={s.row}><Button title="Salvează cheia Groq" onPress={saveGroqKey}/><Button title={groqTestBusy?"Se testează…":"Testează Groq"} kind="secondary" onPress={testGroq} disabled={groqTestBusy||atenaBusy}/></View>
          <Text style={s.muted}>{groqTestStatus}</Text>
          <Text style={s.muted}>{groqKey?"Cheia Groq este salvată local.":"Cheia Groq nu este configurată."}</Text>
        </Panel>
        <Panel>
          <View style={{alignItems:'center',paddingVertical:8}}>
            <View style={[s.atenaOrb,{backgroundColor:atenaActive?'#125B55':'#17344A',borderColor:atenaActive?C.green:C.cyan}]}><Text style={{fontSize:34}}>🎙️</Text></View>
            <Text style={{color:atenaActive?C.green:C.muted,fontWeight:'900',marginTop:10}}>{atenaActive?(atenaListening?'ASCULTĂ':'MATEI ESTE ACTIV'):'MATEI ESTE OPRIT'}</Text>
            <Button title={atenaActive?'OPREȘTE MATEI':'ACTIVEAZĂ CONVERSAȚIA VOCALĂ'} onPress={toggleAtena}/>
            <Text style={[s.muted,{textAlign:'center',marginTop:10}]}>{atenaStatus}</Text>
          </View>
        </Panel>
        <Panel>
          <Text style={s.sectionLabel}>CONVERSAȚIE</Text>
          {atenaMessages.map((message,index)=><View key={'atena-msg-'+index} style={{alignSelf:message.role==='user'?'flex-end':'stretch',maxWidth:'96%',backgroundColor:message.role==='user'?'#17344A':'#14283D',borderColor:C.line,borderWidth:1,borderRadius:12,padding:11,marginBottom:8}}>
            <Text style={{color:message.role==='user'?C.cyan:C.green,fontWeight:'800',fontSize:11,marginBottom:4}}>{message.role==='user'?'TU':'MATEI'}</Text>
            <Text style={s.body}>{message.text}</Text>
          </View>)}
        </Panel>
        {atenaBusy&&<Text style={s.muted}>Atena pregătește răspunsul…</Text>}
        <View style={s.row}>
          <Button title={isNightQuiet?'🔇 DIFUZOR OPRIT':'🔊 DIFUZOR PORNIT'} kind={isNightQuiet?'secondary':'primary'} onPress={()=>{const next=speakerOverride===null?!((clockNow.getHours()>=22||clockNow.getHours()<7)):null;setSpeakerOverride(next);if(next===true||(next===null&&(clockNow.getHours()>=22||clockNow.getHours()<7)))Speech.stop();}}/>
          <Button title="Oprește vocea lui Atena" kind="secondary" onPress={interruptAtenaSpeech}/>
        </View>
        <Text style={[s.muted,{textAlign:'center',marginTop:6}]}>{speakerOverride===null?'Program automat: 22:00–07:00. Apasă difuzorul pentru modificare manuală.':speakerOverride?'Silențios manual. Apasă difuzorul pentru revenire la program automat.':'Sunet pornit manual. Apasă difuzorul pentru revenire la program automat.'}</Text>
      </>}
      {tab==='tickets'&&<>
        <Heading>Bilete manuale <Button title="Șterge" kind="ghost" small onPress={clearTickets}/></Heading>
        <Panel><Text style={s.body}>Selecțiile adăugate din cotele reale apar aici. Nu generăm bilete AI fără cote și probabilități verificate.</Text><Text style={s.muted}>Selecții salvate: {tickets.length}</Text></Panel>
        {tickets.map((x)=><Panel key={x.id}>
          <Text style={s.body}>{x.match}</Text><Text style={s.muted}>{x.market} · {x.selection} · cotă {x.odd??'—'}</Text>
          <View style={s.row}><Tag color={x.status==='won'?C.green:x.status==='lost'?C.red:x.status==='void'?C.muted:C.yellow}>{x.status==='won'?'CÂȘTIGAT':x.status==='lost'?'PIERDUT':x.status==='void'?'ANULAT':'ÎN AȘTEPTARE'}</Tag>
            <Button title="Câștigat" small kind="secondary" onPress={()=>setResult(x.id,'won')}/><Button title="Pierdut" small kind="secondary" onPress={()=>setResult(x.id,'lost')}/><Button title="Void" small kind="ghost" onPress={()=>setResult(x.id,'void')}/></View>
        </Panel>)}
        {!tickets.length&&<Panel><Text style={s.muted}>Nu ai adăugat încă selecții. Deschide un meci și alege o cotă disponibilă.</Text></Panel>}
      </>}
      {tab==='history'&&<>
        <Heading>Istoric și performanță</Heading>
        <Panel><Text style={s.statValue}>{history.length}</Text><Text style={s.muted}>Rezultate înregistrate manual</Text><Text style={s.body}>Istoricul păstrează rezultatele pe care le marchezi. Nu pretinde că AI-ul a învățat sau s-a optimizat automat din date neverificate.</Text></Panel>
        {history.slice(0,50).map((x,i)=><Panel key={i}><Text style={s.body}>{x.match||'Selecție'}</Text><Text style={s.muted}>{x.market} · {x.selection} · {x.status}</Text></Panel>)}
      </>}
      {tab==='settings'&&<>
        <Heading>Conectare furnizori</Heading>
        <Panel>
          <Tag color={apiKey?C.green:C.yellow}>API-FOOTBALL</Tag>
          <Text style={s.body}>Introdu cheia API-Football aici. Aplicația o salvează local pe telefon și o folosește direct pentru testarea conexiunii și solicitarea cotelor. Nu o trimite în conversație.</Text>
          <TextInput value={keyDraft} onChangeText={setKeyDraft} placeholder="API-Football key" placeholderTextColor={C.muted} secureTextEntry autoCapitalize="none" autoCorrect={false} style={s.input}/>
          <View style={s.row}><Button title="Salvează cheia" onPress={saveKey}/><Button title="Testează API" kind="secondary" onPress={testApi} disabled={busy}/></View>
          <Text style={s.body}>{apiStatus}</Text>
          <Button title="Șterge cheia de pe telefon" kind="ghost" onPress={()=>{setKeyDraft('');saveKey();}}/>
        </Panel>
        <Panel>
          <Tag color={C.green}>PRINȚESA · GROQ CU CĂUTARE WEB</Tag>
          <Text style={s.body}>Motor conversațional rapid Groq, cu browser_search integrat pentru informații actuale. Cheia se păstrează local pe telefon. Planul gratuit are limite de utilizare care pot varia în funcție de model și cont.</Text>
          <TextInput value={groqDraft} onChangeText={setGroqDraft} placeholder="Cheie Groq API (gsk_...)" placeholderTextColor={C.muted} secureTextEntry autoCapitalize="none" autoCorrect={false} style={s.input}/>
          <View style={s.row}><Button title="Salvează cheia Groq" onPress={saveGroqKey}/><Button title={groqTestBusy?"Se testează…":"Testează Groq + internet"} kind="secondary" onPress={testGroq} disabled={groqTestBusy||atenaBusy}/></View>
          <Text style={s.muted}>{groqTestStatus}</Text>
          <Text style={s.muted}>{groqKey?'Cheia Groq este salvată local.':'Cheia Groq nu este configurată.'}</Text>
        </Panel>

        <Panel>
          <Tag color={C.cyan}>GOOGLE GEMINI · 3.5 FLASH LITE</Tag>
          <Text style={s.body}>Motor de rezervă Google Gemini. Modelul setat în test este gemini-3.5-flash-lite, cu Google Search dacă proiectul permite funcția. Cheia se păstrează local pe telefon.</Text>
          <TextInput value={geminiDraft} onChangeText={setGeminiDraft} placeholder="Cheie Google Gemini API (AIza...)" placeholderTextColor={C.muted} secureTextEntry autoCapitalize="none" autoCorrect={false} style={s.input}/>
          <View style={s.row}><Button title="Salvează cheia Gemini" onPress={saveGeminiKey}/><Button title={geminiTestBusy?"Se testează…":"Testează Gemini 3.5"} kind="secondary" onPress={testGemini} disabled={geminiTestBusy||atenaBusy}/></View>
          <Text style={s.muted}>{geminiTestStatus}</Text>
          <Text style={s.muted}>{geminiKey?'Cheia Gemini este salvată local.':'Cheia Gemini nu este configurată.'}</Text>
        </Panel>
        <Panel><Tag color={C.purple}>THE RUNDOWN</Tag><Text style={s.body}>Conectorul TheRundown nu este activat în această versiune. Nu afișăm date ca și cum ar fi conectate.</Text></Panel>
        <Panel><Tag color={C.blue}>DATE PUBLICE</Tag><Text style={s.body}>Meciurile din feed-ul public sunt orientative și pot avea întârzieri. Pentru cote live este necesar un furnizor API cu plan și endpoint-uri care permit accesul.</Text><Text style={s.muted}>Stocarea cheii pe dispozitiv este locală; nu este un seif hardware și nu trebuie partajată.</Text></Panel>
      </>}
      <View style={{height:24}}/>
    </ScrollView>
    {busy&&<View style={s.loading}><ActivityIndicator color={C.cyan}/><Text style={s.muted}>Se încarcă…</Text></View>}
    <View style={s.footer}><Text style={s.footerText}>AI HUB FOTBAL · Datele și cotele pot fi incomplete. Pariurile implică risc.</Text></View>
  </SafeAreaView>;
}

const s=StyleSheet.create({
  safe:{flex:1,backgroundColor:C.bg},top:{paddingHorizontal:18,paddingTop:12,paddingBottom:14,flexDirection:'row',alignItems:'center',justifyContent:'space-between'},
  brand:{fontSize:24,fontWeight:'900',letterSpacing:1,color:C.text},subbrand:{fontSize:9,color:C.muted,letterSpacing:1.6,marginTop:3},
  tabs:{flexDirection:'row',flexWrap:'wrap',paddingHorizontal:10,paddingBottom:8,borderBottomWidth:1,borderColor:C.line},
  tab:{paddingVertical:9,paddingHorizontal:9,marginRight:3,borderRadius:10},tabActive:{backgroundColor:'#123044'},tabText:{fontSize:11,fontWeight:'800',color:C.muted},
  scroll:{flex:1},content:{padding:15,paddingBottom:25},panel:{backgroundColor:C.panel,borderWidth:1,borderColor:C.line,borderRadius:16,padding:15,marginBottom:12},
  hero:{padding:19,backgroundColor:'#10283A'},heroTitle:{fontSize:21,fontWeight:'900',color:C.text,marginTop:9,marginBottom:6},
  muted:{fontSize:12,color:C.muted,lineHeight:18},body:{fontSize:13,color:C.text,lineHeight:20,marginTop:7},h2:{fontSize:17,fontWeight:'900',color:C.text},
  heading:{marginTop:12,marginBottom:10,flexDirection:'row',alignItems:'center',justifyContent:'space-between'},stats:{flexDirection:'row',gap:8,marginVertical:13},
  stat:{flex:1,padding:12,alignItems:'center'},statValue:{fontSize:24,fontWeight:'900',color:C.cyan},tag:{alignSelf:'flex-start',paddingHorizontal:9,paddingVertical:5,borderRadius:20,borderWidth:1},
  button:{backgroundColor:'#167B83',paddingHorizontal:13,paddingVertical:10,borderRadius:10,alignItems:'center',justifyContent:'center',marginTop:8},
  buttonSecondary:{backgroundColor:C.panel2,borderWidth:1,borderColor:C.line},buttonGhost:{backgroundColor:'transparent',paddingHorizontal:7},
  buttonSmall:{paddingHorizontal:9,paddingVertical:7,marginTop:0},buttonText:{color:'#FFFFFF',fontSize:12,fontWeight:'900'},
  matchCard:{backgroundColor:C.panel,borderWidth:1,borderColor:C.line,borderRadius:15,padding:14,marginBottom:10},
  matchMeta:{flexDirection:'row',justifyContent:'space-between',marginBottom:9},comp:{fontSize:10,color:C.cyan,fontWeight:'800',maxWidth:'55%'},
  team:{fontSize:17,fontWeight:'900',color:C.text},vs:{fontSize:9,color:C.muted,marginVertical:3,fontWeight:'800'},
  matchBottom:{flexDirection:'row',justifyContent:'space-between',marginTop:10,paddingTop:9,borderTopWidth:1,borderColor:C.line},
  atenaOrb:{width:94,height:94,borderRadius:47,borderWidth:2,alignItems:'center',justifyContent:'center'},
  input:{backgroundColor:C.panel2,borderWidth:1,borderColor:C.line,borderRadius:11,padding:12,color:C.text,marginVertical:10,fontSize:14},
  separator:{height:1,backgroundColor:C.line,marginVertical:13},sectionLabel:{color:C.cyan,fontSize:10,fontWeight:'900',letterSpacing:1},
  oddRow:{flexDirection:'row',alignItems:'center',gap:8,paddingVertical:10,borderBottomWidth:1,borderColor:C.line},odd:{color:C.green,fontWeight:'900',fontSize:16,minWidth:42,textAlign:'right'},
  row:{flexDirection:'row',alignItems:'center',flexWrap:'wrap',gap:7,marginTop:9},loading:{position:'absolute',top:80,right:15,backgroundColor:C.panel,padding:10,borderRadius:10,flexDirection:'row',gap:8,alignItems:'center'},
  footer:{paddingVertical:7,paddingHorizontal:12,borderTopWidth:1,borderColor:C.line},footerText:{fontSize:9,color:C.muted,textAlign:'center'}
});
