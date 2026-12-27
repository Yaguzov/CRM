import {useState} from 'react';
import {api} from './api';
import {dateTime,day,money,params} from './helpers';
import {methods,status,type OrderRow} from './sales';
import {Box,Form,Label,Load,Pager,Search,Table,str,useData,type Client} from './ui';
export function Customers({id,version,refresh}:{id?:number;version:number;refresh:()=>void}){
  const [q,setQ]=useState(''),[page,setPage]=useState(0),[history,setHistory]=useState(0),[edit,setEdit]=useState(false);
  const list=useData<Client[]>(id?'':'/customers'+params({q,page}),version);
  const customer=useData<Client&{orders:OrderRow[]}>(id?'/customers/'+id+params({page:history}):'',version);
  const c=customer.data;
  const form=(actionId?:number)=><Box title={actionId?'Редактирование клиента':'Новый клиент'}><Form dispatch={refresh} onDone={()=>setEdit(false)}
    action={async f=>{const r=await api<{id:number}>('/customers'+(actionId?'/'+actionId:''),{name:str(f,'name'),phone:str(f,'phone'),notes:str(f,'notes')},actionId?'PUT':'POST');
      if(!actionId)location.hash='/customers/'+r.id;}}>
    <div className="fields"><Label title="Имя"><input name="name" required maxLength={120} defaultValue={c?.name}/></Label><Label title="Телефон"><input name="phone" type="tel" required maxLength={50} defaultValue={c?.phone}/></Label></div>
    <Label title="Заметка"><textarea name="notes" maxLength={1000} defaultValue={c?.notes}/></Label>
  </Form></Box>;
  if(id){
    return <><a href="#/customers" className="back">← Все клиенты</a><Load {...customer}/>{c&&<>
      <Box title={c.name} aside={<button className="secondary" onClick={()=>setEdit(!edit)}>Изменить</button>}><p><a href={'tel:'+c.phone}>{c.phone}</a></p>{c.notes&&<p className="pre">{c.notes}</p>}</Box>
      {edit&&form(id)}
      <Box title="История заказов"><Table heads={['Заказ','Создан','Выдача','Сумма','Статус']} rows={c.orders.slice(0,25).map(o=>[<a href={'#/sales/'+o.id}>#{o.id}</a>,<span className="nowrap">{dateTime(o.created_at)}</span>,<span className="nowrap">{dateTime(o.due_at)}</span>,money(o.total),status[o.status]])}/><Pager page={history} set={setHistory} more={c.orders.length>25}/></Box>
    </>}</>;
  }
  return <><div className="toolbar"><Search q={q} set={v=>{setQ(v);setPage(0)}} placeholder="Имя или телефон"/><button onClick={()=>setEdit(!edit)}>Новый клиент</button></div>
    {edit&&form()}<Box title="Карточки клиентов"><Load {...list}/>{list.data&&<><Table heads={['Клиент','Телефон','Заметка']} rows={list.data.slice(0,25).map(c=>[<a href={'#/customers/'+c.id}>{c.name}</a>,c.phone,c.notes||'—'])}/><Pager page={page} set={setPage} more={list.data.length>25}/></>}</Box></>
}
type Total={date:string;payments:{method:string;received:number;refunded:number}[];net:number;losses:number;completed:{orders:number;revenue:number;cost:number};unpaid:{orders:number;total:number}};
export function Report({version}:{version:number}){
  const [selected,set]=useState(day());
  const report=useData<Total>('/report'+params({date:selected}),version);
  const d=report.data;
  return <><div className="toolbar"><Label title="Дата отчёта (Бишкек)"><input type="date" value={selected} onChange={e=>set(e.target.value||day())}/></Label></div>
  <Load {...report}/>{d&&<><div className="metrics"><Box title="Поступления минус возвраты"><strong>{money(d.net)}</strong></Box><Box title="Списания и корректировки"><strong>{money(d.losses)}</strong></Box><Box title="Долг по открытым заказам"><strong>{money(d.unpaid.total)}</strong><p className="muted">Заказов: {d.unpaid.orders}</p></Box></div>
    <Box title="Оплаты по способу"><Table heads={['Способ','Поступило','Возвращено','Итого']} rows={d.payments.map(p=>[methods[p.method],money(p.received),money(p.refunded),money(p.received-p.refunded)])}/></Box>
    <Box title="Завершённые продажи"><div className="facts"><div><small>Заказов</small>{d.completed.orders}</div><div><small>Выручка</small>{money(d.completed.revenue)}</div><div><small>Себестоимость</small>{money(d.completed.cost)}</div></div></Box></>}</>;
}
type Member={id:number;username:string;role:string;enabled:boolean};
const roles:Record<string,string>={OWNER:'Владелец',MANAGER:'Менеджер',EMPLOYEE:'Сотрудник'};
export function Staff({shop,version,refresh}:{shop:string;version:number;refresh:()=>void}){
  const [edit,setEdit]=useState<Member|true>();
  const list=useData<Member[]>('/staff',version);
  const u=edit===true?undefined:edit;
  return <><div className="toolbar"><button onClick={()=>setEdit(edit?undefined:true)}>Добавить сотрудника</button></div>
    {edit&&<Box title={u?'Изменить сотрудника: '+u.username:'Новый сотрудник'}><Form key={u?.id??0} dispatch={refresh} onDone={()=>setEdit(undefined)} action={f=>api('/staff'+(u?'/'+u.id:''),{username:str(f,'username'),password:str(f,'password'),role:str(f,'role'),enabled:f.has('enabled')},u?'PUT':'POST')}>
      <div className="fields">{!u&&<Label title="Логин"><input name="username" required maxLength={150}/></Label>}
      <Label title={u?'Новый пароль (необязательно)':'Пароль'}><input type="password" name="password" autoComplete="new-password" minLength={12} required={!u}/></Label>
      <Label title="Роль"><select name="role" defaultValue={u?.role??'EMPLOYEE'}>{Object.entries(roles).map(([k,v])=><option key={k} value={k}>{v}</option>)}</select></Label></div>
      <label className="check"><input name="enabled" type="checkbox" defaultChecked={u?.enabled??true}/>Активен</label>
    </Form></Box>}
    <Box title="Команда"><Load {...list}/>{list.data&&<Table heads={['Логин','Роль','Статус','Действие']} rows={list.data.map(x=>[x.username,roles[x.role],x.enabled?'Активен':'Отключён',<button className="link" onClick={()=>setEdit(x)}>Изменить</button>])}/>}</Box>
    <Box title="Магазин"><Form dispatch={refresh} action={f=>api('/shop',{name:str(f,'name')},'PUT')}><Label title="Название магазина"><input name="name" defaultValue={shop} required maxLength={120}/></Label></Form></Box>
  </>;
}
