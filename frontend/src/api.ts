type Csrf={header:string;token:string};
let token: Csrf | undefined;
export class ApiError extends Error { status:number; constructor(message:string,status:number){super(message);this.status=status;} }
export async function api<T>(path:string,data?:unknown,method='POST'):Promise<T>{
  const headers:Record<string,string>={Accept:'application/json'};
  const mutate=data!==undefined;
  if(mutate){
    token ??= await api<Csrf>('/csrf');
    headers[token.header]=token.token;
    headers['Content-Type']=data instanceof URLSearchParams?'application/x-www-form-urlencoded':'application/json';
  }
  const res=await fetch('/api'+path,{method:mutate?method:'GET',cache:'no-store',headers,body:mutate?(data instanceof URLSearchParams?data:JSON.stringify(data)):undefined});
  if(!res.ok){
    const body=await res.json().catch(()=>({}));
    if(res.status===403) token=undefined;
    throw new ApiError(body.message || ({401:'Войдите в CRM.',403:'Нет доступа. Обновите страницу, если сеанс закончился.',404:'Запись не найдена.',400:'Проверьте данные формы.'}[res.status]) || 'Не удалось выполнить запрос.',res.status);
  }
  if(path.startsWith('/session/')) token=undefined;
  if(!res.headers.get('content-type')?.includes('json')) return undefined as T;
  return res.json() as Promise<T>;
}
