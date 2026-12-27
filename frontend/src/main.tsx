import {useEffect,useState} from 'react';
import {createRoot} from 'react-dom/client';
import {api,ApiError} from './api';
import {route} from './helpers';
import {Box,Form,Label,str} from './ui';
import {Catalog} from './catalog';
import {Stock} from './stock';
import {Sales} from './sales';
import {Customers,Report,Staff} from './people';
import './style.css';

type Session={username:string;role:'OWNER'|'MANAGER'|'EMPLOYEE';shop:string};
const nav=[['stock','Склад'],['sales','Продажи'],['catalog','Каталог'],['customers','Клиенты'],['report','Отчёт'],['staff','Управление']];
function App(){
  const [locationKey,setLocation]=useState(location.hash),[session,setSession]=useState<Session|null>(),[error,setError]=useState(''),[rev,setRev]=useState(0);
  useEffect(()=>{const onHash=()=>setLocation(location.hash);window.addEventListener('hashchange',onHash);return()=>window.removeEventListener('hashchange',onHash)},[]);
  function readSession(){
    setError('');
    return api<Session>('/session').then(setSession,e=>{
      if(e instanceof ApiError && e.status===401)setSession(null);
      else{setSession(null);setError('Не удалось связаться с CRM. Проверьте, запущен ли сервер.')}
    })
  }
  useEffect(()=>{void readSession()},[]);
  const refresh=()=>{setRev(v=>v+1);void readSession()};
  if(session===undefined)return <main className="login-shell"><p>Загрузка…</p></main>;
  if(!session)return <main className="login-shell"><Box title="Вход в Flower CRM"><p className="muted">Рабочее пространство цветочного магазина</p>
    {error&&<p className="error">{error}</p>}<Form label="Войти" action={async f=>{
      try{await api('/session/login',new URLSearchParams({username:str(f,'username'),password:str(f,'password')}));await readSession()}
      catch(e){if(e instanceof ApiError&&e.status===401)throw new Error('Проверьте логин и пароль.');throw e;}
    }}><Label title="Логин"><input name="username" autoComplete="username" required/></Label><Label title="Пароль"><input name="password" type="password" autoComplete="current-password" required/></Label></Form></Box></main>;
  const manager=session.role!=='EMPLOYEE',owner=session.role==='OWNER';
  const links=nav.filter(([k])=>(k!=='staff'||owner)&&(k!=='report'||manager));
  const [raw,id]=route(locationKey); const tab=links.some(([k])=>k===raw)?raw:'stock';
  const x={version:rev,refresh,manager};
  return <><header className="top"><div className="shell top-line"><a href="#/stock" className="brand"><span aria-hidden="true">✿</span><div>Flower CRM<small>{session.shop}</small></div></a>
    <div className="identity"><span>{session.username}</span><button className="secondary" onClick={async()=>{try{await api('/session/logout',{});setSession(null)}catch(e){setError((e as Error).message)}}}>Выйти</button></div></div>
    <nav className="shell" aria-label="Разделы">{links.map(([k,label])=><a key={k} aria-current={tab===k?'page':undefined} href={'#/'+k}>{label}</a>)}</nav>
  </header><main className="shell workspace"><h1>{links.find(([k])=>k===tab)?.[1]}</h1>{error&&<p role="alert" className="error">{error}</p>}
    {tab==='stock'&&<Stock {...x}/>}
    {tab==='sales'&&<Sales {...x} id={id}/>}
    {tab==='catalog'&&<Catalog {...x}/>}
    {tab==='customers'&&<Customers key={id??0} {...x} id={id}/>}
    {tab==='report'&&<Report version={rev}/>}
    {tab==='staff'&&<Staff {...x} shop={session.shop}/>}
  </main></>
}
createRoot(document.getElementById('root')!).render(<App/>);
