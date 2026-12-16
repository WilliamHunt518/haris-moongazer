package server.model.agents;

import server.model.Coordinate;

/**
 * A real (or externally simulated) vehicle that joined through the vehicle gateway (server.vehicles).
 *
 * <p>Allocation, tasks, scans, the map and the logs treat it like any other agent. The difference is movement: its
 * position, heading, altitude and battery come from the vehicle's telemetry, never from the sim. Its route is what
 * the gateway turns into missions for the vehicle. The sim only checks arrival against the reported position, with
 * a tolerance in metres because GPS never lands exactly on a point.
 */
public class AgentReal extends Agent {

    // Shown in the client (serialised with the state)
    private final String platform;        // e.g. "dji-msdk5", "mavlink", "fake"
    private final String model;           // e.g. "DJI Mini 4 Pro"
    private String link = "ok";           // ok | stale (no telemetry for a while) | lost
    private String control = "haris";     // haris (accepts HARIS missions) | pilot (pilot has taken over)
    private String flightState = "unknown"; // landed | flying | rth | landing | unknown
    private String vehicleMessage = "";   // last warning from the vehicle or the safety checks, for the operator

    private transient double arrivalRadius;

    public AgentReal(String id, Coordinate coordinate, String platform, String model, double arrivalRadius, double maxSpeed) {
        super(id, coordinate, false);
        this.platform = platform;
        this.model = model;
        this.arrivalRadius = arrivalRadius;
        this.speed = maxSpeed;           // used by allocation to estimate travel times
        this.altitude = 0;
        setMarker("UAV");
    }

    /** Applies one telemetry message. Battery is 0..1, altitude in metres above take-off, heading in degrees. */
    public synchronized void applyTelemetry(double lat, double lng, Double altitude, Double heading, Double battery) {
        setCoordinate(new Coordinate(lat, lng));
        if (altitude != null) this.altitude = altitude;
        if (heading != null) this.heading = heading;
        if (battery != null) this.battery = Math.max(0, Math.min(1, battery));
        heartbeat();
    }

    /** Position comes from telemetry; there is nothing to simulate. */
    @Override
    public void moveTowardsDestination() { }

    @Override
    void performFlocking() { }

    @Override
    protected boolean isReached(Coordinate goal) {
        if (goal == null)
            return true;
        return getCoordinate().getDistance(goal) <= arrivalRadius;
    }

    public String getPlatform() { return platform; }
    public String getModel() { return model; }
    public String getLink() { return link; }
    public void setLink(String link) { this.link = link; }
    public String getControl() { return control; }
    public void setControl(String control) { this.control = control; }
    public String getFlightState() { return flightState; }
    public void setFlightState(String flightState) { this.flightState = flightState; }
    public String getVehicleMessage() { return vehicleMessage; }
    public void setVehicleMessage(String vehicleMessage) { this.vehicleMessage = vehicleMessage; }
}
