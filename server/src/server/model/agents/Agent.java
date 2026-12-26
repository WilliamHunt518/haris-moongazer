package server.model.agents;

import server.Simulator;
import server.model.terrain.Movement;
import server.model.Coordinate;
import server.model.MObject;
import server.model.hazard.Hazard;
import server.model.task.Task;

import java.io.Serializable;
import java.util.*;
import java.util.logging.Logger;

/**
 * @author Feng Wu, Yuai Liu
 */
/* Edited by Will */
public abstract class Agent extends MObject implements Serializable {

    private static final Logger LOGGER = Logger.getLogger(Agent.class.getName());

    private static final long serialVersionUID = 5561040348988016571L;
    /** Max heading change per tick; scales with step size so turning per second is tick-rate independent. */
    protected static double unitTurningAngle() { return 0.5d * Simulator.instance.getStepScale(); }
    //static final float unitTimeBatteryConsumption = 0.00025F;
    static final float unitTimeBatteryConsumption = 0.000025F;
    // Study-era engine (dev_verification, used by the PFM studies): 5 m per sim-second at 5x time, and
    // 0.00025 battery per tick at 25 ticks/s. See State.isLegacyStudyPhysics().
    static final double LEGACY_SPEED = 5.0;
    static final double LEGACY_BATTERY_PER_TICK = 0.00025;
    static final double LEGACY_TICKS_PER_TICK = 5.0;  // 25 study-era ticks per second / 5 ticks per second now

    /** Base battery drain per tick, matching the study-era drain per real second when legacy physics is on. */
    protected static double baseBatteryPerTick() {
        double perBaseTick = Simulator.instance.getState().isLegacyStudyPhysics()
                ? LEGACY_BATTERY_PER_TICK * LEGACY_TICKS_PER_TICK : unitTimeBatteryConsumption;
        return perBaseTick * Simulator.instance.getTickFraction();
    }

    /** Multiplier for per-tick battery variance and noise, so legacy scenarios keep their per-second values. */
    protected static double perTickScale() {
        return (Simulator.instance.getState().isLegacyStudyPhysics() ? LEGACY_TICKS_PER_TICK : 1.0)
                * Simulator.instance.getTickFraction();
    }
    private static final double EPS = 1e-5;

    /** The stand-in altitude of a simulated drone that nobody has given a height. */
    public static final double UNSET_ALTITUDE = 3.0;

    //Used in client
    protected double altitude;
    protected double battery;
    protected double heading;
    private String marker;
    // How the agent gets about (scenario "movement"); GROUND and WATER follow the scenario's terrain
    protected Movement movement = Movement.AIR;
    private boolean manuallyControlled = false;
    // A real drone that its pilot is flying, or that waits on the ground: not HARIS's to move, but it can be given a task
    private boolean takesTasks = false;
    protected final List<Coordinate> route;
    private final List<Coordinate> tempRoute;
    protected double speed;
    private String allocatedTaskId;
    private double timeInAir;
    private boolean simulated;
    private boolean timedOut;
    private boolean working;

    protected String type;
    protected boolean visible = true;

    //Used in server but not in client
    private transient long lastHeartbeat;
    private transient boolean startSearching;
    private transient boolean stopped;
    protected List<Task> taskQueue =  new ArrayList<>();
    protected List<Coordinate> coordQueue = new ArrayList<>();

    private List<String> agentTeam = new ArrayList<>();

    public Agent(String id, Coordinate position, boolean simulated) {
        super(id, position);

        this.simulated = simulated;

        // Sensible range 5-20m/s e.g.:
        // DJI Phantom 4 Pro V2.0 S-Mode = 20.1168 m/s
        // DJI Mavic 3 C-Mode = 5 m/s
        speed = Simulator.instance.getState().isLegacyStudyPhysics() ? LEGACY_SPEED : 12.0;
        heading = 0.0;
        battery = 1.0;
        altitude = UNSET_ALTITUDE;
        timeInAir = 0.0;
        route = new Vector<>();
        tempRoute = new Vector<>();
        startSearching = false;
        working = false;
        allocatedTaskId = "";
        timedOut = false;
        type = "standard";

        this.lastHeartbeat = System.currentTimeMillis();
    }

    /**
     * Move an agent towards its current destination.
     */
    abstract void moveTowardsDestination();

    /**
     * Move an agent based on the average headings of its neighbours.
     */
    abstract void performFlocking();

    /**
     * Step an agent for this tick
     */
    public void step(Boolean flockingEnabled) {
        Task task = this.getTask();
        if (task != null) {
            //Ensure agent's goal is set to task coordinate in case task is moved
            if(task.getType() == Task.TASK_PATROL || task.getType() == Task.TASK_REGION) {
                if (!isWorking() && route.size() > 0) {
                    //TODO this is very inefficient so have removed it for now. Only need to recalculate point if task moves.
                    //route.set(route.size() - 1, ((PatrolTask) task).getNearestPointAbsolute(this));
                }
            } else if(route.size() > 0) {
                route.set(route.size() - 1, task.getCoordinate());
            }

            //Move agents
            if (!route.isEmpty() && !isCurrentDestinationReached()) {
                if (!getSearching()) {
                    moveTowardsDestination();
                    timeInAir += 1.0 / Simulator.instance.getTickRate();
                }
                if (isCurrentDestinationReached() && this.route.size() > 1)
                    this.route.remove(0);
            }
        } else if (flockingEnabled){
            performFlocking();
        }

        //Check for hazard hits
        for(Hazard hazard : Simulator.instance.getState().getHazards()) {
            if(hazard.inRange(this.getCoordinate()))
                Simulator.instance.getState().addHazardHit(hazard.getType(), this.getCoordinate());
        }

        //Always add 'no hazard' to track explored areas.
        Simulator.instance.getState().addHazardHit(Hazard.NONE, this.getCoordinate());
    }

    public void incrementTimeInAir(){
        timeInAir += 1.0 / Simulator.instance.getTickRate();
    }

    /**
     * Stop an agent - should maintain its current position.
     */
    public void stop() {
        this.stopped = true;
    }

    /**
     * Un-stop an agent - should now move towards its goal.
     */
    public void resume() {
        this.stopped = false;
    }

    public boolean isStopped() {
        return this.stopped;
    }

    public boolean isSimulated() {
        return simulated;
    }

    public void heartbeat() {
        this.lastHeartbeat = System.currentTimeMillis();
        if(this.isTimedOut()) {
            LOGGER.info("Reconnected with agent " + this.getId());
            this.setTimedOut(false);
        }
    }

    public long getMillisSinceLastHeartbeat() {
        return System.currentTimeMillis() - this.lastHeartbeat;
    }

    public boolean isManuallyControlled() {
        return manuallyControlled;
    }

    public boolean takesTasks() {
        return takesTasks;
    }

    public void setTakesTasks(boolean takesTasks) {
        this.takesTasks = takesTasks;
    }

    public void toggleManualControl() {
        manuallyControlled = !manuallyControlled;
    }

    public void setManuallyControlled(boolean manuallyControlled) {
        this.manuallyControlled = manuallyControlled;
    }

    public void setWorking(boolean workingStatus) {
        this.working = workingStatus;
    }

    public boolean isWorking() {
        return this.working;
    }

    public double getTime(Coordinate start, Coordinate target) {
        return this.predictPathLength(start, target, this.getSpeed()) / (this.speed + 1e-6);
    }

    public double getEnergyConsumption(Coordinate start, Coordinate target) {
        double time = this.getTime(start, target);
        return time * unitTimeBatteryConsumption;
    }

    public void setHeading(double heading) {
        this.heading = heading;
    }

    Coordinate getCurrentDestination() {
        return this.route.get(0);
    }

    Coordinate getFinalDestination() {
        return this.route.get(this.route.size() - 1);
    }

    public String getAllocatedTaskId() {
        return allocatedTaskId;
    }

    public void setAllocatedTaskId(String taskId) {
        this.allocatedTaskId = taskId;

    }

    public Task getTask() {
        return allocatedTaskId != null ? Simulator.instance.getState().getTask(this.allocatedTaskId) : null;
    }

    public Collection<Task> getAllTasks(){
        return Simulator.instance.getState().getTasks();
    }

    public double getSpeed() {
        return speed;
    }

    public void setSpeed(double speed) {
        this.speed = speed;
    }

    public double getAltitude() {
        return altitude;
    }

    public void setAltitude(double altitude) {
        this.altitude = altitude;
    }

    public double getHeading() {
        return heading;
    }

    public void setSearching(boolean searching) {
        this.startSearching = searching;
    }

    public boolean getSearching() {
        return this.startSearching;
    }

    public List<Coordinate> getRoute() {
        return route;
    }

    /**
     * Appends this coord to the route
     * @param coord
     */
    public void addToRoute(Coordinate coord) {
        List<Coordinate> rt;
        if (this.route.isEmpty()) {
            rt = new ArrayList<>();
        } else {
            rt = getRoute();
        }
        rt.add(coord);
        setRoute(rt);
    }

    public void setRoute(List<Coordinate> route) {
        synchronized (this.route) {
            this.route.clear();
            this.route.addAll(route);
        }
    }

    /**
     * Adds this coordinate to the start of the route
     * @param location
     */
    public void prependToRoute(Coordinate location) {
        synchronized (this.route) {
            List<Coordinate> currentRoute = new ArrayList<>(route);
            this.route.clear();
            if (!currentRoute.get(0).equals(location)) {
                this.route.add(location);
            }
            this.route.addAll(currentRoute);
        }
    }

    public void clearRoute() {
        synchronized (this.route) {
            this.route.clear();
        }
    }

    public List<Coordinate> getTempRoute() {
        return tempRoute;
    }

    public void setTempRoute(List<Coordinate> route) {
        synchronized (this.tempRoute) {
            this.tempRoute.clear();
            this.tempRoute.addAll(route);
        }
    }

    public void clearTempRoute() {
        synchronized (this.tempRoute) {
            this.tempRoute.clear();
        }
    }

    protected double getEPS(){
        return EPS;
    }

    public boolean isCurrentDestinationReached() {
        return isReached(this.getCurrentDestination());
    }

    public boolean isFinalDestinationReached() {
        synchronized (this.route) {
            return isReached(this.getFinalDestination());
        }
    }

    protected boolean isReached(Coordinate goal) {
        if(goal == null)
            return true;
        Coordinate position = this.getCoordinate();
        return Math.abs(goal.getLatitude() - position.getLatitude()) < EPS &&
                Math.abs(goal.getLongitude() - position.getLongitude()) < EPS;
    }

    private void onTimeOut() {
        Simulator.instance.getAllocator().moveToDroppedAllocation(this.getId());
        //Simulator.instance.changeView(true);
    }

    public boolean isTimedOut() {
        return timedOut;
    }

    public void setTimedOut(boolean timedOut) {
        if(!this.timedOut && timedOut)
            this.onTimeOut();
        this.timedOut = timedOut;
        if(!timedOut)
            heartbeat();
    }

    public void setBattery(double battery) {
        this.battery = battery;
    }

    public double getBattery() {
        return battery;
    }

    // This method returns an approximation of the length of a planned path
    // It only calcualtes the coordinates that the agent will cover when it turnning its angle
    // Then the method just estimates the euclidean distance between the point at which the agent stops turning and the goal
    public double predictPathLength(Coordinate start, Coordinate goal, double speed) {
        int turningRouteLength = 0;

        Coordinate aCoordinate = new Coordinate(start.getLatitude(), start.getLongitude());
        double aHeading = this.heading;

        double targetDir = aCoordinate.getAngle(goal);
        double angle = aHeading - targetDir;

        // Currently the speed of the agent is fixed, so when the goal is very close to the agent,
        // the path is very likely to be a circle around the goal so the turnning loop becomes infinity.
        // So when the goal is very close to the agent, then just estimate the euclidean distance
        // (this could affect the quality of the allocation plan)
        if (((Math.abs(goal.getLatitude() - start.getLatitude()) > 0.01) &&
                (Math.abs(goal.getLongitude() - start.getLongitude()) < 0.01))) {

            while (Math.abs(angle) > 0.02) {
                // The turn can circle the goal for ever (or not turn at all when paused): give up and estimate
                if (turningRouteLength > 5000) return start.getDistance(goal);

                targetDir = aCoordinate.getAngle(goal);

                angle = aHeading - targetDir;

                Double updateLatitude;
                Double updateLongitude;

                if (Math.abs(angle) > 0.02) {
                    if (targetDir > 0) {
                        if (aHeading > 0) {
                            if (targetDir > aHeading) {
                                aHeading = aHeading + unitTurningAngle();
                            } else {
                                aHeading = aHeading - unitTurningAngle();
                            }
                        } else if (aHeading < 0 && (targetDir - aHeading > Math.PI)) {
                            aHeading = (aHeading - unitTurningAngle());
                            if (aHeading < 0 - Math.PI) {
                                aHeading = Math.PI + (aHeading % Math.PI);
                            }
                        } else {
                            aHeading = aHeading + unitTurningAngle();
                        }
                    } else if (targetDir <= 0) {
                        if (aHeading < 0) {
                            if (targetDir > aHeading) {
                                aHeading = aHeading + unitTurningAngle();
                            } else {
                                aHeading = aHeading - unitTurningAngle();
                            }
                        } else if (aHeading > 0 && (aHeading - targetDir > Math.PI)) {
                            aHeading = aHeading + unitTurningAngle();
                            if (aHeading > Math.PI) {
                                aHeading = 0 - Math.PI + (aHeading % Math.PI);
                            }
                        } else {
                            aHeading = aHeading - unitTurningAngle();
                        }
                    }


                    updateLatitude = aCoordinate.getLatitude() + speed * (Math.sin(aHeading) / (60.0 * 1852.0));
                    updateLongitude = aCoordinate.getLongitude() + speed * (Math.cos(aHeading) / (60.0 * 1852.0));

                    turningRouteLength += 1;
                    aCoordinate.setLatitude(updateLatitude);
                    aCoordinate.setLongitude(updateLongitude);
                }

            }

            return turningRouteLength * speed + aCoordinate.getDistance(goal);
        } else {
            return start.getDistance(goal);
        }
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getType() {
        return type;
    }

    public boolean isVisible() {
        return visible;
    }

    public void setVisible(boolean visible) {
        this.visible = visible;
    }

    /** Tasks this agent will take on after its current one (used by the team heatmap modes). */
    public List<Task> getQueuedTasks() {
        return taskQueue;
    }

    /** What a 3D companion draws it as when it is not what its movement says: "helicopter" (scenario "model"), or null. */
    private String craft;

    public String getCraft() {
        return craft;
    }

    public void setCraft(String craft) {
        this.craft = craft;
    }

    public Movement getMovement() {
        return movement;
    }

    public void setMovement(Movement movement) {
        this.movement = movement == null ? Movement.AIR : movement;
    }

    public List<String> getAgentTeam() {
        return agentTeam;
    }

    public void setAgentTeam(List<String> agentTeam) {
        // TODO Temp workaround for demo is to lock in groups as unchangeable
        if (this.agentTeam.isEmpty()) {
            this.agentTeam = agentTeam;
        }
    }

    @Override
    public String toString() {
        return "Agent{" +
                "id=" + getId() +
                "heading=" + heading +
                ", route=" + route +
                ", allocatedTaskId='" + allocatedTaskId + '\'' +
                ", working=" + working +
                ", stopped=" + stopped +
                '}';
    }

    public String getMarker() {
        return this.marker;
    }

    public void setMarker(String mkr) {
        this.marker = mkr;
    }
}
