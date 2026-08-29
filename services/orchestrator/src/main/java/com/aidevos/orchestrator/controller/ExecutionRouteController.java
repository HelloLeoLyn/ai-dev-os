package com.aidevos.orchestrator.controller;
import com.aidevos.orchestrator.executionroute.*; import com.aidevos.orchestrator.manager.AgentManager; import java.util.List; import org.springframework.http.*; import org.springframework.web.bind.annotation.*; import org.springframework.web.server.ResponseStatusException;
@RestController @RequestMapping("/api/execution-routes") public class ExecutionRouteController {
 private final ExecutionRouteService service; private final ExecutionRouteMigrationDiagnosticRepository diagnostics; private final AgentManager agents;
 public ExecutionRouteController(ExecutionRouteService s,ExecutionRouteMigrationDiagnosticRepository d,AgentManager a){service=s;diagnostics=d;agents=a;}
 @GetMapping public List<ExecutionRoute> list(){return service.list();}
 @GetMapping("/migration-diagnostics") public List<ExecutionRouteMigrationDiagnostic> diagnostics(){return diagnostics.getAll().stream().filter(d->{var a=agents.getAgent(d.getAgentId());return a!=null&&a.isEnabled()&&a.isRequiresExecutionRoute();}).toList();}
 @GetMapping("/{id}") public ResponseEntity<ExecutionRoute> get(@PathVariable String id){ExecutionRoute r=service.get(id);return r==null?ResponseEntity.notFound().build():ResponseEntity.ok(r);}
 @PostMapping public ResponseEntity<ExecutionRoute> create(@RequestBody ExecutionRoute r){return ResponseEntity.status(HttpStatus.CREATED).body(service.save(r));}
 @PutMapping("/{id}") public ResponseEntity<?> update(@PathVariable String id,@RequestBody ExecutionRoute r){try{r.setRouteId(id);return ResponseEntity.ok(service.save(r));}catch(IllegalStateException e){return ResponseEntity.status(HttpStatus.CONFLICT).body(e.getMessage());}catch(IllegalArgumentException e){return ResponseEntity.badRequest().body(e.getMessage());}}
 @PostMapping("/{id}/enabled") public ResponseEntity<?> enabled(@PathVariable String id,@RequestBody EnableRequest req){try{return ResponseEntity.ok(service.setEnabled(id,req.enabled()));}catch(IllegalStateException e){return ResponseEntity.status(HttpStatus.CONFLICT).body(e.getMessage());}}
 @DeleteMapping("/{id}") public ResponseEntity<Void> delete(@PathVariable String id){service.delete(id);return ResponseEntity.noContent().build();}
 @PostMapping("/{id}/probe") public com.aidevos.orchestrator.probe.ProbeResult probe(@PathVariable String id){try{return service.probe(id);}catch(IllegalArgumentException e){throw new ResponseStatusException(HttpStatus.NOT_FOUND,e.getMessage());}}
 public record EnableRequest(boolean enabled){}
}
