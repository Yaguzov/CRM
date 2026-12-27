import {useEffect,useState,type FormEvent,type ReactNode} from 'react';
import {api} from './api';
export function useData<T>(path:string,version=0){
  const [state,set]=useState<{path:string;data?:T;error?:string}>({path});
  useEffect(()=>{
    let live=true;
    if(!path) return;
    set(old=>old.path===path?old:{path});
    api<T>(path).then(data=>{if(live)set({path,data})},(e:Error)=>{if(live)set({path,error:e.message})});
    return ()=>{live=false};
  },[path,version]);
  return state.path===path?state:{path};
}
export function Form({children,action,label='Сохранить',onDone,dispatch}:{children:ReactNode;action:(f:FormData)=>Promise<unknown>;label?:string;onDone?:()=>void;dispatch?:()=>void}){
  const [busy,setBusy]=useState(false),[message,setMessage]=useState('');
  async function submit(e:FormEvent<HTMLFormElement>){
    e.preventDefault();
    if(busy)return;
    const data=new FormData(e.currentTarget);
    setMessage('');setBusy(true);
    try{await action(data);dispatch?.();onDone?.()}catch(e){setMessage((e as Error).message)}finally{setBusy(false)}
  }
  return <form onSubmit={submit}>{children}{message&&<p className="error" role="alert">{message}</p>}<div className="form-actions"><button type="submit" disabled={busy}>{busy?'Сохраняем…':label}</button></div></form>
}
export function Label({title,children}:{title:string;children:ReactNode}){return <label className="field"><span>{title}</span>{children}</label>}
export function Box({title,children,aside}:{title:string;children:ReactNode;aside?:ReactNode}){return <section className="box"><header className="section-head"><h2>{title}</h2>{aside}</header>{children}</section>}
export function Table({heads,rows,empty='Пока нет записей'}:{heads:string[];rows:ReactNode[][];empty?:string}){
  if(!rows.length)return <p className="muted empty">{empty}</p>;
  return <div className="table-wrap" tabIndex={0} role="region" aria-label={heads.join(', ')}><table><thead><tr>{heads.map(h=><th key={h} scope="col">{h}</th>)}</tr></thead><tbody>{rows.map((r,i)=><tr key={i}>{r.map((c,j)=><td key={j}>{c}</td>)}</tr>)}</tbody></table></div>
}
export function Pager({page,set,more}:{page:number;set:(n:number)=>void;more:boolean}){
  return page>0||more?<div className="pager"><button type="button" className="secondary" disabled={!page} onClick={()=>set(page-1)}>Назад</button><span>Стр. {page+1}</span><button type="button" className="secondary" disabled={!more} onClick={()=>set(page+1)}>Далее</button></div>:null;
}
export function Search({q,set,placeholder='Поиск'}:{q:string;set:(s:string)=>void;placeholder?:string}){
  return <input className="search" type="search" aria-label={placeholder} value={q} onChange={e=>set(e.target.value)} placeholder={placeholder} maxLength={100}/>;
}
export function Load({data,error}:{data?:unknown;error?:string}) {
  return error?<p className="error" role="alert">{error}</p>:data===undefined?<p className="muted">Загрузка…</p>:null;
}
export const str=(f:FormData,k:string)=>String(f.get(k)??'');
export const num=(f:FormData,k:string)=>Number(str(f,k));
export type Ref={id:number;name:string};
export type Product=Ref&{sku:string;price:number;unit:'stem'|'piece';category_id:number;category:string;threshold:number;active:boolean;available:number};
export type Client=Ref&{phone:string;notes:string};
export type Recipe=Ref&{price:number;active:boolean};
export function Options({items,label='Выберите…'}:{items:Ref[];label?:string}){
  return <><option value="">{label}</option>{items.map(o=><option key={o.id} value={o.id}>{o.name}</option>)}</>;
}
