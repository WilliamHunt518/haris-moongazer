package server.model.task;

import com.google.gson.JsonObject;
import com.google.gson.JsonSerializationContext;
import server.model.Coordinate;

/**
 * A path for one real drone: flown with the remote and repeated by HARIS, or drawn on the map (server.vehicles.FlownPath
 * holds the points). Its marker is where the path starts, or, before anything has been recorded, where it should.
 *
 * <p>Being given to a drone never makes the drone move: the gateway holds it until a person starts the path, with the
 * switch on the remote or on the Mission page. It stays when it has been flown, so that it can be flown again.
 */
public class PathTask extends Task {

    private volatile String path;           // the path's file on this computer; null while it is still to be recorded
    private volatile boolean flown;

    public PathTask(String id, Coordinate start) {
        super(id, Task.TASK_PATH, start);
    }

    /** The path it stands for, which begins here. */
    public void setPath(String path, Coordinate start) {
        this.path = null;
        setCoordinate(start);
        this.path = path;
        flown = false;
    }

    public String getPath() { return path; }

    public boolean isFlown() { return flown; }

    public void setFlown() { flown = true; }

    /** Once there is a path the marker stays at its start; dragging it wouldn't move the path. */
    @Override
    public void setCoordinate(Coordinate coordinate) {
        if (path == null) super.setCoordinate(coordinate);
    }

    @Override
    boolean perform() {
        return false;
    }

    @Override
    public JsonObject serialize(JsonSerializationContext context) {
        JsonObject o = super.serialize(context);
        o.addProperty("recorded", path != null);
        return o;
    }
}
