import {useState} from 'react';
import {api} from './api';
import {day,dateOnly,dateTime,money,params} from './helpers';
import {Box,Form,Label,Load,Options,Pager,Search,Table,num,str,useData,type Ref,type Product} from './ui';
type Batch={id:number;name:string;supplier:string;arrived_on:string;expires_on?:string;available:number;expired:boolean;unit_cost?:number};
type Movement={id:number;name:string;batch_id:number;kind:string;quantity:number;reason:string;created_at:string};
const movement:Record<string,string>={receipt:'Приход',waste:'Списание',reserve:'Резерв',return:'Возврат резерва',adjust:'Корректировка'};
export function Stock({manager,version,refresh}:{manager:boolean;version:number;refresh:()=>void}){
  const [q,setQ]=useState(''),[pages,setPages]=useState([0,0,0]),[form,setForm]=useState<'supplier'|'receipt'|Batch>(),[request,setRequest]=useState('');
  const page=(i:number,v:number)=>setPages(p=>p.map((x,k)=>i===k?v:x));
  const products=useData<Product[]>('/products'+params({q,active:'true',page:pages[0]}),version);
  const batches=useData<Batch[]>('/batches'+params({q,page:pages[1]}),version);
  const movements=useData<Movement[]>('/movements'+params({page:pages[2]}),version);
  const suppliers=useData<Ref[]>(form==='receipt'?'/suppliers':'',version);
  const choices=useData<Ref[]>(form==='receipt'?'/products/choices':'',version);
  const open=(f:typeof form)=>{setRequest(crypto.randomUUID());setForm(f)};
  const saved=()=>setForm(undefined);
  return <><div className="toolbar"><Search q={q} set={v=>{setQ(v);setPages([0,0,0])}} placeholder="Найти товар на складе"/>{manager&&<><button onClick={()=>open('receipt')}>Новый приход</button><button className="secondary" onClick={()=>open('supplier')}>Добавить поставщика</button></>}</div>
  {form==='supplier'&&<Box title="Новый поставщик"><Form onDone={()=>open('receipt')} dispatch={refresh} action={f=>api('/suppliers',{name:str(f,'name'),contact:str(f,'contact')})}><div className="fields"><Label title="Название"><input name="name" required maxLength={120}/></Label><Label title="Контакт"><input name="contact" maxLength={120}/></Label></div></Form></Box>}
  {form==='receipt'&&<Box title="Приход товара"><Load {...choices}/><Load {...suppliers}/><Form key={request} onDone={saved} dispatch={refresh} action={f=>api('/batches',{productId:num(f,'product'),supplierId:num(f,'supplier'),quantity:num(f,'quantity'),unitCost:num(f,'cost'),arrivedOn:str(f,'arrival'),expiresOn:str(f,'expiry')||null,requestKey:request})}>
    <div className="fields"><Label title="Товар"><select required name="product"><Options items={choices.data??[]}/></select></Label><Label title="Поставщик"><select required name="supplier"><Options items={suppliers.data??[]}/></select></Label>
    <Label title="Количество"><input name="quantity" type="number" min={1} max={1000000} required/></Label><Label title="Цена закупки за единицу, сом"><input name="cost" type="number" min={0} step=".01" required/></Label><Label title="Дата прихода"><input name="arrival" type="date" defaultValue={day()} required/></Label><Label title="Годен до"><input name="expiry" type="date"/></Label></div>
  </Form></Box>}
  {form&&typeof form==='object'&&<Box title={'Изменить партию #'+form.id+' · '+form.name}><Form key={request} onDone={saved} dispatch={refresh} action={f=>api('/batches/'+form.id+'/change',{action:str(f,'action'),quantity:num(f,'quantity'),reason:str(f,'reason'),requestKey:request})}><div className="fields">
  <Label title="Операция"><select name="action"><option value="waste">Списать указанное количество</option><option value="count">Записать пересчитанный остаток</option></select></Label><Label title={'Количество (учтено '+form.available+')'}><input type="number" name="quantity" min={0} max={form.available} required/></Label><Label title="Причина"><input name="reason" required maxLength={250}/></Label></div></Form></Box>}
  <Box title="Остатки"><Load {...products}/>{products.data&&<><Table heads={['Товар','Артикул','Доступно','Минимум']} rows={products.data.slice(0,25).map(v=>[v.name,v.sku,<strong className={v.threshold>0&&v.available<=v.threshold?'warn':''}>{v.available}</strong>,v.threshold])}/><Pager page={pages[0]} set={v=>page(0,v)} more={products.data.length>25}/></>}</Box>
  <Box title="Партии"><Load {...batches}/>{batches.data&&<><Table heads={['Товар','Поставщик','Приход','Годен до','Остаток',...(manager?['Закупка','Операция']:[])]} rows={batches.data.slice(0,25).map(b=>[<>{b.name} <small>#{b.id}</small></>,b.supplier,<span className="nowrap">{dateOnly(b.arrived_on)}</span>,b.expired?<span className="warn nowrap">{dateOnly(b.expires_on)} · истёк</span>:<span className="nowrap">{dateOnly(b.expires_on)}</span>,b.available,...(manager?[money(b.unit_cost),<button className="link" onClick={()=>open(b)}>Изменить</button>]:[])])}/><Pager page={pages[1]} set={v=>page(1,v)} more={batches.data.length>25}/></>}</Box>
  <Box title="Движения"><Load {...movements}/>{movements.data&&<><Table heads={['Дата','Товар','Операция','Кол-во','Причина']} rows={movements.data.slice(0,25).map(v=>[<span className="nowrap">{dateTime(v.created_at)}</span>,v.name,movement[v.kind],v.quantity,v.reason||'—'])}/><Pager page={pages[2]} set={v=>page(2,v)} more={movements.data.length>25}/></>}</Box></>
}
