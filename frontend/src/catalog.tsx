import {useState} from 'react';
import {api} from './api';
import {CatalogAiChat} from './catalog-ai';
import {money,params} from './helpers';
import {Box,Form,Label,Load,Options,Pager,Search,Table,num,str,useData,type Ref,type Product} from './ui';
export function Catalog({manager,version,refresh}:{manager:boolean;version:number;refresh:()=>void}){
  const [chat,setChat]=useState(false);
  const [q,setQ]=useState(''),[page,setPage]=useState(0),[edit,setEdit]=useState<Product|true>(),[category,setCategory]=useState<Ref|true>();
  const p=useData<Product[]>('/products'+params({q,page}),version), c=useData<Ref[]>('/categories',version);
  const item=edit===true?undefined:edit, cat=category===true?undefined:category;
  return <><div className="toolbar"><Search q={q} set={v=>{setQ(v);setPage(0)}} placeholder="Название или артикул"/>{manager&&<><button onClick={()=>setEdit(edit?undefined:true)}>Новый товар</button><button className="secondary" onClick={()=>setCategory(category?undefined:true)}>Категории</button><button className="secondary" aria-expanded={chat} onClick={()=>setChat(!chat)}>{chat?'Закрыть чат':'Чат с ИИ'}</button></>}</div>
    {manager&&chat&&<CatalogAiChat refresh={refresh}/>}
    {category&&<Box title="Категории"><div className="chips">{c.data?.map(v=><button key={v.id} className="secondary" onClick={()=>setCategory(v)}>{v.name}</button>)}<button className="secondary" onClick={()=>setCategory(true)}>Добавить</button></div><Form key={cat?.id??0} onDone={()=>setCategory(undefined)} dispatch={refresh}
      action={f=>api('/categories'+(cat?'/'+cat.id:''),{name:str(f,'name')},cat?'PUT':'POST')}><Label title={cat?'Новое название':'Название категории'}><input name="name" required maxLength={100} defaultValue={cat?.name}/></Label></Form></Box>}
    {edit&&<Box title={item?'Редактирование товара':'Новый товар'}><Form key={item?.id??0} onDone={()=>setEdit(undefined)} dispatch={refresh}
      action={f=>api('/products'+(item?'/'+item.id:''),{categoryId:num(f,'category'),name:str(f,'name'),sku:str(f,'sku'),unit:str(f,'unit'),price:num(f,'price'),threshold:num(f,'threshold'),active:f.has('active')},item?'PUT':'POST')}>
      <div className="fields"><Label title="Название"><input name="name" defaultValue={item?.name} required maxLength={150}/></Label><Label title="Артикул"><input name="sku" defaultValue={item?.sku} required maxLength={32}/></Label>
      <Label title="Категория"><select name="category" defaultValue={item?.category_id??''} required><Options items={c.data??[]}/></select></Label><Label title="Единица"><select name="unit" defaultValue={item?.unit??'stem'}><option value="stem">Стебель</option><option value="piece">Штука</option></select></Label>
      <Label title="Цена продажи, сом"><input name="price" type="number" min={0} max={99999999.99} step=".01" defaultValue={item?.price??0} required/></Label><Label title="Порог остатка"><input name="threshold" type="number" min={0} max={1000000} defaultValue={item?.threshold??0} required/></Label></div><label className="check"><input type="checkbox" name="active" defaultChecked={item?.active??true}/>Активен</label>
    </Form></Box>}
    <Box title="Каталог товаров"><Load {...p}/>{p.data&&<><Table heads={['Товар','Артикул','Категория','Ед.','Цена','Остаток','Статус',...(manager?['Действие']:[])]} rows={p.data.slice(0,25).map(v=>[v.name,v.sku,v.category,v.unit==='stem'?'Стебель':'Штука',money(v.price),v.available,v.active?'Активен':'Скрыт',...(manager?[<button className="link" onClick={()=>setEdit(v)}>Изменить</button>]:[])])}/><Pager page={page} set={setPage} more={p.data.length>25}/></>}</Box></>
}
