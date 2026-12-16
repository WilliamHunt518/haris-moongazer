package server.model.task;

import server.model.Coordinate;
import server.model.agents.Agent;
import server.model.terrain.Movement;

import java.util.ArrayList;

public class GroundTask extends Task {
    public GroundTask(String id, Coordinate coordinate) {
        super(id, Task.TASK_GROUND, coordinate);
    }

    @Override
    boolean perform() {
        //Nothing to perform once task location has been reached.
        return true;
    }

    /**
     * A rescue is only done when a ground vehicle or boat gets there: a drone flying over the casualty (for example the
     * one that took its scan) must not complete it.
     */
    @Override
    protected ArrayList<Agent> getArrivedAgents() {
        ArrayList<Agent> arrived = super.getArrivedAgents();
        arrived.removeIf(a -> a.getMovement() == Movement.AIR);
        return arrived;
    }

    public void setPriority(int priority) {
        this.priority = priority;
    }

}
