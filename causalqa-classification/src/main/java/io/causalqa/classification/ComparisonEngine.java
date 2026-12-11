package io.causalqa.classification;

import io.causalqa.core.*;
import io.causalqa.core.Model.*;
import io.causalqa.scenario.Scenario;
import io.causalqa.diff.SemanticDiff;
import io.causalqa.invariants.InvariantEngine;
import io.causalqa.causality.CausalGraph;
import java.util.*;

/** Fail-closed release decision with explicit data completeness and evidence provenance. */
public final class ComparisonEngine {
    public enum Status { PASS, REGRESSION, EXPECTED_CHANGE, FLAKY, INFRA_ERROR, INCONCLUSIVE, BLOCKED }
    public record Finding(String observation,SemanticDiff.Difference difference) {
        public String signature(){return observation+"|"+difference.type()+"|"+difference.path();}
        public Object json(){return Json.obj("observation",observation,"signature",signature(),"difference",difference.json());}
    }
    public record Comparison(Status status,boolean complete,List<Finding> findings,List<InvariantEngine.Check> baselineChecks,List<InvariantEngine.Check> candidateChecks,CausalGraph.Result graph,List<String> notes,String baselineRun,String candidateRun,String baselineVersion,String candidateVersion,String scenarioDigest,String policyDigest){
        public Comparison {findings=List.copyOf(findings);baselineChecks=List.copyOf(baselineChecks);candidateChecks=List.copyOf(candidateChecks);notes=List.copyOf(notes);}
        public boolean releaseAllowed(){return complete&&(status==Status.PASS||status==Status.EXPECTED_CHANGE);}
        public Set<String> signatures(){Set<String> out=new TreeSet<>();findings.stream().filter(f->!f.difference().allowed()).forEach(f->out.add(f.signature()));candidateChecks.stream().filter(c->c.verdict()==InvariantEngine.Verdict.FAIL).forEach(c->out.add("invariant|"+c.id()));return Collections.unmodifiableSet(out);}
        public Object json(){return Json.obj("status",status.name(),"complete",complete,"releaseAllowed",releaseAllowed(),"baselineRun",baselineRun,"candidateRun",candidateRun,"baselineVersion",baselineVersion,"candidateVersion",candidateVersion,"scenarioDigest",scenarioDigest,"policyDigest",policyDigest,"findings",findings.stream().map(Finding::json).toList(),"baselineChecks",baselineChecks.stream().map(InvariantEngine.Check::json).toList(),"candidateChecks",candidateChecks.stream().map(InvariantEngine.Check::json).toList(),"graph",graph.json(),"notes",notes,"signatures",signatures());}
    }
    public Comparison compare(Scenario scenario,Policy policy,Run a,Run b){
        List<String> notes=new ArrayList<>();List<Finding> findings=new ArrayList<>();Set<String> divergent=new TreeSet<>();
        if(a.runId().equals(b.runId())||!a.scenarioDigest().equals(scenario.digest())||!b.scenarioDigest().equals(scenario.digest())||!a.fixture().equals(scenario.fixture())||!b.fixture().equals(scenario.fixture())||a.seed()!=scenario.seed()||b.seed()!=scenario.seed()){
            notes.add("Run identities, scenario digests, fixture or seed do not establish a comparable pair");return result(Status.BLOCKED,false,findings,List.of(),List.of(),CausalGraph.analyze(List.of(),Set.of()),notes,scenario,policy,a,b);}
        var am=a.byId();var bm=b.byId();Set<String> expected=Policy.expected(scenario);Set<String> all=new TreeSet<>(am.keySet());all.addAll(bm.keySet());all.addAll(expected);
        Set<String> steps=scenario.byId().keySet();boolean baselineComplete=a.outcome()==Outcome.COMPLETE&&am.keySet().equals(expected)&&Set.copyOf(a.completed()).equals(steps)&&a.observations().stream().allMatch(Observation::complete)&&successfulHttp(scenario,a);
        boolean candidateComplete=b.outcome()==Outcome.COMPLETE&&bm.keySet().equals(expected)&&Set.copyOf(b.completed()).equals(steps)&&b.observations().stream().allMatch(Observation::complete)&&successfulHttp(scenario,b);
        boolean complete=baselineComplete&&candidateComplete;
        if(!Policy.provenance(scenario,a)||!Policy.provenance(scenario,b)){notes.add("Observation provenance does not match the compiled scenario");return result(Status.BLOCKED,false,findings,List.of(),List.of(),CausalGraph.analyze(List.of(),Set.of()),notes,scenario,policy,a,b);}
        if(!baselineComplete)notes.add("Baseline is not a complete successful execution");if(!candidateComplete)notes.add("Candidate is not a complete successful execution");
        // Global bijection across explicitly approved UUID paths, not arbitrary substitution.
        Map<String,String> forward=new HashMap<>(),reverse=new HashMap<>();
        for(String id:all){var x=am.get(id);var y=bm.get(id);if(x==null||y==null){complete=false;continue;}if(!x.complete()||!y.complete()){complete=false;continue;}
            if(!x.kind().equals(y.kind())||!x.component().equals(y.component())||!x.step().equals(y.step())||!new TreeSet<>(x.parents()).equals(new TreeSet<>(y.parents()))){findings.add(new Finding(id,new SemanticDiff.Difference("",SemanticDiff.Type.VALUE,Json.obj("kind",x.kind().name(),"component",x.component(),"step",x.step(),"parents",x.parents()),Json.obj("kind",y.kind().name(),"component",y.component(),"step",y.step(),"parents",y.parents()),false,"Observation provenance changed")));divergent.add(id);}
            List<SemanticDiff.Rule> rules=policy.normalization().getOrDefault(id,List.of());
            for(var rule:rules)if(rule.mode()==SemanticDiff.Mode.UUID){Object av=Json.at(x.data(),rule.path()),bv=Json.at(y.data(),rule.path());if(av instanceof String aa&&bv instanceof String bb){String old=forward.putIfAbsent(aa,bb),other=reverse.putIfAbsent(bb,aa);if(old!=null&&!old.equals(bb)||other!=null&&!other.equals(aa)){findings.add(new Finding(id,new SemanticDiff.Difference(rule.path(),SemanticDiff.Type.VALUE,av,bv,false,"Inconsistent logical identity mapping")));divergent.add(id);}}}
            for(var rule:rules)if(rule.mode()!=SemanticDiff.Mode.ALLOW_ADDED&&Json.at(x.data(),rule.path())==Json.MISSING&&Json.at(y.data(),rule.path())==Json.MISSING){complete=false;notes.add("Required comparison rule path absent: "+id+rule.path());}
            var diff=new SemanticDiff(rules).compare(x.data(),y.data());if(!diff.complete())complete=false;for(var d:diff.differences()){findings.add(new Finding(id,d));if(!d.allowed()&&d.type()!=SemanticDiff.Type.INVALID_RULE)divergent.add(id);}
            if(findings.size()>20000){complete=false;notes.add("Comparison output budget exceeded");break;}
        }
        var ac=InvariantEngine.evaluate(policy.invariants(),a);var bc=InvariantEngine.evaluate(policy.invariants(),b);
        boolean baselineValid=ac.stream().allMatch(x->x.verdict()==InvariantEngine.Verdict.PASS);boolean candidateViolation=bc.stream().anyMatch(x->x.verdict()==InvariantEngine.Verdict.FAIL);
        if(bc.stream().anyMatch(x->x.verdict()==InvariantEngine.Verdict.UNKNOWN))complete=false;
        if(!baselineValid){complete=false;notes.add("Baseline fails or cannot establish explicit invariant oracle");}
        var graph=CausalGraph.analyze(b.observations(),divergent);if(!graph.complete()||!CausalGraph.analyze(a.observations(),Set.of()).complete())complete=false;
        Status status;
        boolean confirmed=baselineComplete&&baselineValid&&(!divergent.isEmpty()||candidateViolation);
        if(a.outcome()==Outcome.INFRA_ERROR||b.outcome()==Outcome.INFRA_ERROR)status=Status.INFRA_ERROR;
        else if(a.outcome()==Outcome.BLOCKED||b.outcome()==Outcome.BLOCKED)status=Status.BLOCKED;
        else if(confirmed)status=Status.REGRESSION;
        else if(!complete)status=Status.INCONCLUSIVE;
        else if(!findings.isEmpty())status=Status.EXPECTED_CHANGE;
        else status=Status.PASS;
        if(status==Status.REGRESSION)notes.add("First observed divergence is not proof of root cause");
        if(!complete)notes.add("Incomplete evidence blocks release");
        return result(status,complete,findings,ac,bc,graph,notes,scenario,policy,a,b);
    }
    private static boolean successfulHttp(Scenario s,Run run){if(s.fixture().equals("recorded"))return true;return run.observations().stream().filter(o->o.kind()==Kind.HTTP).allMatch(o->Json.equal(Json.at(o.data(),"/status"),200));}
    private Comparison result(Status status,boolean complete,List<Finding> fs,List<InvariantEngine.Check> ac,List<InvariantEngine.Check> bc,CausalGraph.Result graph,List<String> notes,Scenario s,Policy p,Run a,Run b){return new Comparison(status,complete,fs,ac,bc,graph,notes,a.runId(),b.runId(),a.version(),b.version(),s.digest(),p.digest());}
    public record Stability(Status status,int runs,List<Status> outcomes,Set<String> commonSignatures,String note){public Object json(){return Json.obj("status",status.name(),"runs",runs,"outcomes",outcomes.stream().map(Enum::name).toList(),"commonSignatures",commonSignatures,"note",note);}}
    public static Stability stability(List<Comparison> comparisons){if(comparisons.size()<2)return new Stability(Status.INCONCLUSIVE,comparisons.size(),comparisons.stream().map(Comparison::status).toList(),Set.of(),"At least two independent comparisons required");var first=comparisons.getFirst();Set<String> ids=new HashSet<>();for(var c:comparisons)if(!c.scenarioDigest().equals(first.scenarioDigest())||!c.policyDigest().equals(first.policyDigest())||!c.baselineVersion().equals(first.baselineVersion())||!c.candidateVersion().equals(first.candidateVersion())||!ids.add(c.baselineRun())||!ids.add(c.candidateRun()))return new Stability(Status.BLOCKED,comparisons.size(),comparisons.stream().map(Comparison::status).toList(),Set.of(),"Comparisons must use separate runs and identical scenario/policy");List<Status> outcomes=comparisons.stream().map(Comparison::status).toList();Set<String> common=new TreeSet<>(first.signatures());comparisons.forEach(c->common.retainAll(c.signatures()));Status status;if(outcomes.contains(Status.INFRA_ERROR))status=Status.INFRA_ERROR;else if(outcomes.contains(Status.BLOCKED))status=Status.BLOCKED;else if(outcomes.contains(Status.INCONCLUSIVE))status=Status.INCONCLUSIVE;else if(comparisons.stream().allMatch(Comparison::releaseAllowed))status=outcomes.contains(Status.EXPECTED_CHANGE)?Status.EXPECTED_CHANGE:Status.PASS;else if(outcomes.stream().allMatch(x->x==Status.REGRESSION)&&!common.isEmpty()&&comparisons.stream().allMatch(c->c.signatures().equals(first.signatures())))status=Status.REGRESSION;else status=Status.FLAKY;return new Stability(status,comparisons.size(),outcomes,Set.copyOf(common),"All original outcomes retained; repeated attempts do not erase failures");}
}
