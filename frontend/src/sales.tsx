import {useState} from 'react';
import {api} from './api';
import {dateTime,money,orderDue,params} from './helpers';
import {Box,Form,Label,Load,Options,Pager,Search,Table,num,str,useData,type Client,type Recipe,type Ref} from './ui';

export type OrderRow={id:number;customer?:string;customer_id?:number;created_at:string;due_at?:string;status:string;delivery:string;total:number;paid:number;address:string;note:string;cost?:number};
type Order=OrderRow&{lines:{id:number;name:string;quantity:number;unit_price:number}[];payments:{id:number;method:string;amount:number;created_at:string;refunded_at?:string}[]};
type Composition=Recipe&{components:{product_id:number;quantity:number;name:string}[]};
export const status:Record<string,string>={reserved:'В резерве',completed:'Продан',cancelled:'Отменён'};
export const methods:Record<string,string>={cash:'Наличные',card:'Карта',transfer:'Перевод'};

function Entries({prefix,products,recipes,initial}:{prefix:string;products:Ref[];recipes?:Recipe[];initial?:{product_id:number;quantity:number}[]}){
  const start=initial?.length?initial:[{product_id:0,quantity:1}];
  const [ids,setIds]=useState(()=>start.map((_,i)=>i)),[next,setNext]=useState(start.length);
  return <fieldset><legend>{prefix}</legend>{ids.map((id,i)=><div className="entry" key={id}>
  <label className="field"><span>{prefix} {i+1}</span><select name="item" defaultValue={start[id]?.product_id?'p:'+start[id].product_id:''} required>
  <option value="">Выберите…</option>
  <optgroup label="Товары">{products.map(p=><option value={'p:'+p.id} key={p.id}>{p.name}</option>)}</optgroup>
  {recipes&&<optgroup label="Букеты">{recipes.filter(v=>v.active).map(r=><option key={r.id} value={'r:'+r.id}>{r.name}</option>)}</optgroup>}
  </select></label><Label title="Количество"><input name="quantity" type="number" min={1} max={1000000} defaultValue={start[id]?.quantity??1} required/></Label>
  <button type="button" className="secondary remove" disabled={ids.length===1} onClick={()=>setIds(ids.filter(x=>x!==id))}>Убрать</button>
  </div>)}<button type="button" className="secondary" disabled={ids.length===50} onClick={()=>{setIds([...ids,next]);setNext(next+1)}}>Добавить строку</button></fieldset>
}
function entries(f:FormData){
  const quantities=f.getAll('quantity').map(Number);
  return f.getAll('item').map((v,i)=>{const [kind,id]=String(v).split(':');return {productId:kind==='p'?Number(id):null,recipeId:kind==='r'?Number(id):null,quantity:quantities[i]}})
}

function ClientLookup(){
  const [q,setQ]=useState(''),[page,setPage]=useState(0),[selected,setSelected]=useState<Client>();
  const clients=useData<Client[]>(q.trim()?'/customers'+params({q,page}):'');
  return <div className="client-picker">
    <input name="customer" type="hidden" value={selected?.id??''}/>
    <Search q={q} set={v=>{setQ(v);setPage(0)}} placeholder="Клиент: имя или телефон"/>
    {selected&&<p>Выбран: <strong>{selected.name}</strong> · {selected.phone} <button className="link" type="button" onClick={()=>setSelected(undefined)}>Снять выбор</button></p>}
    {!!q.trim()&&<><Load {...clients}/>{clients.data&&<><div className="chips">{clients.data.slice(0,25).map(c=><button key={c.id} type="button" className="secondary" onClick={()=>{setSelected(c);setQ('')}}>{c.name} · {c.phone}</button>)}</div>{!clients.data.length&&<p className="muted">Клиент не найден. Создайте карточку в разделе «Клиенты».</p>}<Pager page={page} set={setPage} more={clients.data.length>25}/></>}</>}
  </div>
}

function NewOrder({products,recipes,refresh}:{products:Ref[];recipes:Recipe[];refresh:()=>void}){
  const [key]=useState(()=>crypto.randomUUID());
  const [delivery,setDelivery]=useState('pickup');
  return <Box title="Новый заказ"><Form label="Зарезервировать заказ" dispatch={refresh} action={async f=>{
    const r=await api<{id:number}>('/orders',{customerId:num(f,'customer')||null,delivery:str(f,'delivery'),address:str(f,'address'),dueAt:orderDue(str(f,'due')),note:str(f,'note'),lines:entries(f),requestKey:key});
    location.hash='/sales/'+r.id;
  }}>
    <ClientLookup/><div className="fields">
    <Label title="Получение"><select name="delivery" value={delivery} onChange={e=>setDelivery(e.target.value)}><option value="pickup">Самовывоз</option><option value="courier">Доставка</option></select></Label>
    <Label title="Время предзаказа (Бишкек)"><input name="due" type="datetime-local"/></Label>{delivery==='courier'&&<Label title="Адрес доставки"><input name="address" required maxLength={250}/></Label>}
    <Label title="Заметка"><input name="note" maxLength={300}/></Label></div>
    <Entries prefix="Позиция" products={products} recipes={recipes}/>
  </Form></Box>
}
function RecipeEditor({id,products,version,close,refresh}:{id?:number;products:Ref[];version:number;close:()=>void;refresh:()=>void}){
  const recipe=useData<Composition>(id?'/recipes/'+id:'',version);
  if(id&&!recipe.data)return <Load {...recipe}/>;
  const r=recipe.data;
  return <Box title={r?'Состав букета':'Новый состав букета'}><Form onDone={close} dispatch={refresh} action={f=>api('/recipes'+(id?'/'+id:''),{name:str(f,'name'),price:num(f,'price'),active:f.has('active'),components:entries(f).map(v=>({productId:v.productId,quantity:v.quantity}))},id?'PUT':'POST')}>
    <div className="fields"><Label title="Название"><input name="name" required maxLength={150} defaultValue={r?.name}/></Label><Label title="Цена, сом"><input name="price" required type="number" min={0} step=".01" defaultValue={r?.price}/></Label></div>
    <label className="check"><input name="active" type="checkbox" defaultChecked={r?.active??true}/>Активен</label>
    <Entries prefix="Компонент" products={products} initial={r?.components}/>
  </Form></Box>;
}

function OrderDetails({id,version,refresh}:{id:number;version:number;refresh:()=>void}){
  const o=useData<Order>('/orders/'+id,version), [key,setKey]=useState(()=>crypto.randomUUID());
  const [cancel,setCancel]=useState(false);
  if(!o.data)return <Load {...o}/>;
  const order=o.data,due=Math.round((order.total-order.paid)*100)/100;
  const act=(action:string,fields:object={})=>api('/orders/'+id+'/action',{action,...fields});
  return <><a className="back" href="#/sales">← Все заказы</a><Box title={'Заказ #'+id} aside={<span className="badge">{status[order.status]}</span>}>
    <div className="facts"><div><small>Клиент</small>{order.customer?<a href={'#/customers/'+order.customer_id}>{order.customer}</a>:'Без клиента'}</div><div><small>Получение</small>{order.delivery==='courier'?'Доставка':'Самовывоз'}</div><div><small>Выдача</small>{dateTime(order.due_at)}</div>{order.address&&<div><small>Адрес</small>{order.address}</div>}{order.note&&<div><small>Заметка</small>{order.note}</div>}</div>
    <Table heads={['Позиция','Количество','Цена за единицу']} rows={order.lines.map(l=>[l.name,l.quantity,money(l.unit_price)])}/>
    <div className="facts totals"><div><small>Сумма</small>{money(order.total)}</div><div><small>Оплачено</small>{money(order.paid)}</div><div><small>К оплате</small>{money(due)}</div>{order.cost!==undefined&&<div><small>Себестоимость</small>{money(order.cost)}</div>}</div>
  </Box>
  <Box title="История оплат"><Table heads={['Дата','Способ','Сумма','Возврат']} rows={order.payments.map(p=>[<span className="nowrap">{dateTime(p.created_at)}</span>,methods[p.method],money(p.amount),<span className="nowrap">{dateTime(p.refunded_at)}</span>])}/></Box>
  {order.status==='reserved'&&<>
    {due>0&&<Box title="Записать оплату"><Form key={key} label="Записать" dispatch={refresh} onDone={()=>setKey(crypto.randomUUID())} action={f=>act('pay',{method:str(f,'method'),amount:num(f,'amount'),requestKey:key})}>
    <div className="fields"><Label title="Сумма, сом"><input name="amount" type="number" min=".01" max={due} step=".01" defaultValue={due} required/></Label><Label title="Способ"><select name="method">{Object.entries(methods).map(([m,label])=><option key={m} value={m}>{label}</option>)}</select></Label></div>
    </Form></Box>}
    <Box title="Действия с заказом">
      {due===0&&<Form label="Завершить продажу" dispatch={refresh} action={()=>act('complete')}>{null}</Form>}
      {due>0&&order.paid===0&&!order.due_at&&order.delivery==='pickup'&&<Form label="Наличные: оплатить и завершить" dispatch={refresh} action={()=>act('cash_sale')}>{null}</Form>}
      <button className="secondary danger" onClick={()=>setCancel(!cancel)}>{cancel?'Оставить заказ':'Отменить заказ'}</button>
      {cancel&&<Form label="Подтвердить отмену" dispatch={refresh} onDone={()=>setCancel(false)} action={f=>act('cancel',{refunded:f.has('refund'),expectedRefund:order.paid})}>
        {order.paid>0?<label className="check"><input type="checkbox" name="refund" required/>Я уже вернул клиенту {money(order.paid)} вне CRM.</label>:<p>Резерв вернётся на склад.</p>}
      </Form>}
    </Box>
  </>}
  </>
}

export function Sales({id,manager,version,refresh}:{id?:number;manager:boolean;version:number;refresh:()=>void}){
  const [filter,setFilter]=useState(''),[page,setPage]=useState(0),[create,setCreate]=useState(false),[recipe,setRecipe]=useState<number|true>();
  const orders=useData<OrderRow[]>(id?'':'/orders'+params({status:filter,page}),version), recipes=useData<Recipe[]>(id?'':'/recipes',version);
  const products=useData<Ref[]>((!id&&(create||recipe))?'/products/choices':'',version);
  if(id)return <OrderDetails key={id} id={id} version={version} refresh={refresh}/>;
  return <><div className="toolbar"><button onClick={()=>setCreate(!create)}>{create?'Закрыть форму':'Новый заказ'}</button>
    {manager&&<button className="secondary" onClick={()=>setRecipe(recipe?undefined:true)}>Новый состав букета</button>}
    <select aria-label="Статус заказа" value={filter} onChange={e=>{setFilter(e.target.value);setPage(0)}}><option value="">Все статусы</option>{Object.entries(status).map(([k,v])=><option key={k} value={k}>{v}</option>)}</select></div>
    {create&&(products.data&&recipes.data?<NewOrder products={products.data} recipes={recipes.data} refresh={()=>{refresh();setCreate(false)}}/>:<Load {...products}/>)}
    {recipe&&(products.data?<RecipeEditor key={recipe===true?'new':recipe} id={recipe===true?undefined:recipe} products={products.data} version={version} close={()=>setRecipe(undefined)} refresh={refresh}/>:<Load {...products}/>)}
    <Box title="Заказы"><Load {...orders}/>{orders.data&&<><Table heads={['Заказ','Клиент','Создан','Выдача','Сумма','Статус']} rows={orders.data.slice(0,25).map(o=>[<a href={'#/sales/'+o.id}>#{o.id}</a>,o.customer||'—',<span className="nowrap">{dateTime(o.created_at)}</span>,<span className="nowrap">{dateTime(o.due_at)}</span>,money(o.total),<span className="badge">{status[o.status]}</span>])}/><Pager page={page} set={setPage} more={orders.data.length>25}/></>}</Box>
    <Box title="Составы букетов"><Load {...recipes}/>{recipes.data&&<Table heads={['Букет','Цена','Статус',...(manager?['Действие']:[])]} rows={recipes.data.map(r=>[r.name,money(r.price),r.active?'Активен':'Скрыт',...(manager?[<button className="link" onClick={()=>setRecipe(r.id)}>Изменить</button>]:[])])}/>}</Box></>
}
