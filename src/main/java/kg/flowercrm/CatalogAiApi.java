package kg.flowercrm;

import jakarta.servlet.http.HttpSession;
import java.security.Principal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;
import static kg.flowercrm.Inputs.required;

@RestController
@RequestMapping("/api/catalog-ai")
class CatalogAiApi {
    private static final String PENDING = CatalogAiApi.class.getName()+".pending";
    private final CatalogAiPlanner planner;
    private final CatalogAi service;
    private final StaffRepository staff;
    private final Map<Long,Window> limits=new ConcurrentHashMap<>();

    CatalogAiApi(CatalogAiPlanner planner,CatalogAi service,StaffRepository staff) {
        this.planner=planner; this.service=service; this.staff=staff;
    }

    record Input(String message) {}
    private record Window(long minute,int used) {}
    private record Pending(UUID request,CatalogAi.Proposal proposal) {}

    @GetMapping
    Map<String,Boolean> status() { return Map.of("enabled",planner.enabled()); }

    @PostMapping("/messages")
    CatalogAi.Answer send(Principal principal,HttpSession session,@RequestBody Input input) {
        long actor=actor(principal);
        var text=required(input.message(),800,"Введите команду для каталога.");
        if(!planner.enabled())
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Администратор ещё не подключил модель ИИ.");
        limit(actor);
        var request=UUID.randomUUID();
        Object lock=WebUtils.getSessionMutex(session);
        synchronized(lock){session.setAttribute(PENDING,new Pending(request,null));}
        var result=service.prepare(actor,planner.interpret(text));
        synchronized(lock){
            if(!(session.getAttribute(PENDING) instanceof Pending previous)||!previous.request().equals(request)) throw CatalogAi.expired();
            if(result.proposal()==null)session.removeAttribute(PENDING);
            else session.setAttribute(PENDING,new Pending(request,result.proposal()));
        }
        return result.answer();
    }

    @PostMapping("/proposals/{id}/apply")
    Map<String,String> apply(Principal principal,HttpSession session,@PathVariable UUID id) {
        long actor=actor(principal);
        service.apply(actor,consume(session,id,actor));
        return Map.of("message","Изменение сохранено в каталоге.");
    }

    @PostMapping("/proposals/{id}/discard")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void discard(Principal principal,HttpSession session,@PathVariable UUID id) {
        consume(session,id,actor(principal));
    }

    private CatalogAi.Proposal consume(HttpSession session,UUID id,long actor) {
        synchronized(WebUtils.getSessionMutex(session)){
            if(!(session.getAttribute(PENDING) instanceof Pending p)||p.proposal()==null
                ||!p.proposal().preview().id().equals(id)||p.proposal().actorId()!=actor) throw CatalogAi.expired();
            session.removeAttribute(PENDING);
            return p.proposal();
        }
    }

    private long actor(Principal p) {
        return staff.findByUsername(p.getName()).filter(s->s.enabled&&s.role!=Staff.Role.EMPLOYEE).orElseThrow(
            ()->new ResponseStatusException(HttpStatus.FORBIDDEN,"Нет доступа.")).id;
    }

    private void limit(long actor) {
        long minute=Instant.now().getEpochSecond()/60;
        var a=limits.compute(actor,(k,old)->new Window(minute,old!=null&&old.minute()==minute?Math.min(old.used()+1,11):1));
        if(a.used()>10)throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Слишком много команд. Попробуйте через минуту.");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String,String>> appError(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("message",Objects.requireNonNullElse(e.getReason(),"Не удалось выполнить команду.")));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<Map<String,String>> conflict() {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message","Такая запись уже есть или каталог изменился. Повторите команду."));
    }
}
