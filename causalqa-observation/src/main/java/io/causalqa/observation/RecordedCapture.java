package io.causalqa.observation;

import io.causalqa.core.*;
import io.causalqa.core.Model.*;
import io.causalqa.scenario.Scenario;
import io.causalqa.classification.Policy;
import java.util.*;

/** Offline import of an explicitly normalized observation bundle. Never executes SQL, opens a broker or calls an imported URL. */
public final class RecordedCapture {
    private RecordedCapture(){}
    public static Run read(Scenario scenario,Object bundle){
        if(!scenario.fixture().equals("recorded"))throw new IllegalArgumentException("Offline capture requires a recorded scenario");
        Run run=Run.from(bundle);
        if(!scenario.digest().equals(run.scenarioDigest())||!scenario.fixture().equals(run.fixture())||scenario.seed()!=run.seed())throw new IllegalArgumentException("Capture does not match scenario digest or seed");
        if(!Policy.provenance(scenario,run))throw new IllegalArgumentException("Invalid recorded observation provenance");
        if(run.outcome()==Outcome.COMPLETE&&(!run.byId().keySet().equals(Policy.expected(scenario))||!Set.copyOf(run.completed()).equals(scenario.byId().keySet())||run.observations().stream().anyMatch(o->!o.complete())))throw new IllegalArgumentException("Capture claims completeness without all observations");
        return run;
    }
}
