package maxsum;

import maxsum.Maximizer.MultiKeyMap;
import org.junit.jupiter.api.Test;
import server.Simulator;
import server.model.Coordinate;
import server.model.agents.AgentVirtual;
import server.model.task.Task;
import server.model.task.WaypointTask;

import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The direct maximum gives the same messages as trying every combination. */
class EvaluationFunctionTest {

    @Test
    void directMaximumMatchesTheExhaustiveOne() {
        new Simulator();
        Random r = new Random(3);
        for (int n = 0; n < 400; n++) {
            EvaluationFunction f = new EvaluationFunction();
            Task task = new WaypointTask("T0", new Coordinate(50.93, -1.40));
            task.setGroup(1 + r.nextInt(3));
            if (r.nextInt(4) == 0) task.getAgents().add(new AgentVirtual("there", new Coordinate(50.93, -1.41), null));
            Constraint c = new Constraint(task, f);
            List<Variable> vars = new ArrayList<>();
            MultiKeyMap<Variable, Domain.State, Double> values = new MultiKeyMap<>();
            for (int i = 0; i < 1 + r.nextInt(5); i++) {
                Variable v = new Variable(new AgentVirtual("A" + i, new Coordinate(50.92 + r.nextDouble() / 100, -1.41), null));
                v.addDomain(new Domain.State(task));
                for (int k = 0; k < r.nextInt(3); k++)
                    v.addDomain(new Domain.State(new WaypointTask("T" + (k + 1), new Coordinate(50.94, -1.42))));
                v.addDomain(new Domain.State(new WaypointTask("none", null)));
                for (Domain.State d : v.getDomains())
                    if (r.nextInt(6) > 0) values.put(v, d, (r.nextDouble() - 0.5) * (r.nextBoolean() ? 20000 : 1));
                vars.add(v);
            }
            Variable var = vars.get(0);
            List<Variable> others = vars.subList(1, vars.size());
            for (Domain.State d : var.getDomains())
                assertEquals(Maximizer.computeMaxValue(c, others, values, var, d), f.maxOverOthers(c, others, values, var, d), 1e-6);
        }
    }
}
