import {useEffect, useRef, useState, type FormEvent} from 'react';
import {api} from './api';
import {money} from './helpers';
import {Box,Load,useData} from './ui';

type Change={field:string;before:string|null;after:string};
type Preview={id:string;title:string;changes:Change[];expiresAt:string};
type Product={name:string;sku:string;category:string;price:number;available:number;active:boolean};
type Answer={message:string;products?:Product[];categories?:string[];preview?:Preview|null};
type Entry={id:number;sender:'user'|'assistant';answer:Answer};
const examples=[
  'Найди розы',
  'Покажи список категорий',
  'Поставь цену 120 сом для артикула R-01',
  'Добавь категорию Упаковка',
];

export function CatalogAiChat({refresh}:{refresh:()=>void}){
  const config=useData<{enabled:boolean}>('/catalog-ai');
  const [entries,setEntries]=useState<Entry[]>([]), [draft,setDraft]=useState('');
  const [working,setWorking]=useState<'send'|'apply'|'discard'>();
  const [pending,setPending]=useState<string>();
  const next=useRef(0), inFlight=useRef(false);
  const log=useRef<HTMLDivElement>(null);
  const input=useRef<HTMLTextAreaElement>(null);

  function append(sender:Entry['sender'],answer:Answer){
    const id=next.current++;
    setEntries(old=>[...old.slice(-29),{id,sender,answer}]);
  }

  useEffect(()=>{
    if(log.current)log.current.scrollTop=log.current.scrollHeight;
  },[entries]);

  async function send(e:FormEvent<HTMLFormElement>){
    e.preventDefault();
    const message=draft.trim();
    if(inFlight.current||!message||pending)return;
    inFlight.current=true;
    setWorking('send');setDraft('');
    append('user',{message});
    try{
      const answer=await api<Answer>('/catalog-ai/messages',{message});
      setPending(answer.preview?.id);
      append('assistant',answer);
    }catch(e){append('assistant',{message:(e as Error).message});}
    finally{setWorking(undefined);inFlight.current=false}
  }

  async function settle(id:string,action:'apply'|'discard'){
    if(inFlight.current||id!==pending)return;
    inFlight.current=true;
    setWorking(action);
    try{
      const result=await api<{message:string}>('/catalog-ai/proposals/'+id+'/'+action,{});
      append('assistant',{message:action==='apply'?result.message:'Изменение отменено.'});
      if(action==='apply')refresh();
    }catch(e){append('assistant',{message:(e as Error).message});}
    finally{setPending(undefined);setWorking(undefined);inFlight.current=false}
  }

  return <Box title="Чат с ИИ для каталога">
    <Load {...config}/>
    {config.data&&!config.data.enabled&&<p className="muted">ИИ не подключён. В каталоге по-прежнему можно работать вручную.</p>}
    {config.data?.enabled&&<>
      <p className="muted catalog-ai-note">Найду товар или подготовлю изменение. Для каждой команды указывайте товар или категорию заново. Текст отправляется в OpenAI; не вводите пароли и данные клиентов.</p>
      {entries.length===0&&<div className="chips catalog-ai-examples">{examples.map(example=><button key={example} type="button" className="secondary" onClick={()=>{setDraft(example);input.current?.focus()}}>{example}</button>)}</div>}
      <div className="catalog-ai-log" ref={log} role="log" aria-label="Ответы чата" aria-live="polite">
        {entries.map(({id,sender,answer})=><article key={id} className={'catalog-ai-entry '+sender}>
          <strong>{sender==='user'?'Вы':'Каталог'}</strong>
          <p>{answer.message}</p>
          {!!answer.products?.length&&<ul>{answer.products.map(p=><li key={p.sku}><b>{p.name}</b> ({p.sku}) · {p.category}<br/>{money(p.price)} · в наличии: {p.available}{p.active?'':' · скрыт'}</li>)}</ul>}
          {!!answer.categories?.length&&<ul>{answer.categories.map(c=><li key={c}>{c}</li>)}</ul>}
          {answer.preview&&<div className="catalog-ai-proposal">
            <strong>{answer.preview.title}</strong>
            <dl>{answer.preview.changes.map(v=><div key={v.field}><dt>{v.field}</dt><dd>{v.before!==null&&<><s>{v.before}</s> <span aria-hidden="true">→</span> </>}<b>{v.after}</b></dd></div>)}</dl>
            {pending===answer.preview.id&&<div className="catalog-ai-actions">
              <button type="button" disabled={!!working} onClick={()=>void settle(answer.preview!.id,'apply')}>{working==='apply'?'Применяем…':'Подтвердить'}</button>
              <button type="button" className="secondary" disabled={!!working} onClick={()=>void settle(answer.preview!.id,'discard')}>Отменить</button>
            </div>}
          </div>}
        </article>)}
      </div>
      <form className="catalog-ai-composer" onSubmit={send}>
        <label className="field"><span>Команда для каталога</span><textarea ref={input} rows={2} maxLength={800} value={draft}
          onChange={e=>setDraft(e.target.value)} placeholder="Например: найди белые розы" disabled={!!working||!!pending}/></label>
        <button type="submit" disabled={!!working||!!pending||!draft.trim()}>{working==='send'?'Обрабатываем…':'Отправить'}</button>
      </form>
    </>}
  </Box>;
}
