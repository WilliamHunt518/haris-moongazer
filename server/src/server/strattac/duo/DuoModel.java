package server.strattac.duo;

import server.strattac.Model.Pt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The duo game's state. Public fields, so the state the browser polls is these objects serialised as they are. */
public final class DuoModel {
    private DuoModel() {}

    public static class Drone {
        public String id;
        public String type;
        /** hub, flying, idle (at a mission, no task), waiting (at a task for the rest of its team), working. */
        public String state = "hub";
        /** strategic while at the hub or flying home; tactical while it belongs to a mission. */
        public String owner = DuoRules.STRATEGIC;
        public String missionId;
        /** to_mission, to_task, to_hub, or null when not flying. */
        public String purpose;
        /** The task it is flying to, waiting at or working on. */
        public String taskId;
        /** The tactical plan: the tasks still to do, in order (the current one first). */
        public List<String> chain = new ArrayList<>();
        public Pt pos;
        public Pt from, to;
        public double legStart, legEnd;
    }

    public static class Task {
        public String id;
        public String missionId;
        public int type;
        public String name;
        public Map<String, Integer> need;
        public double workTime;
        public int points;
        public Pt waypoint;
        /** pending, working, completed; unfinished tasks become failed when the game ends. */
        public String status = "pending";
        public boolean discovered;
        public Double discoveredAt;
        public Double startTime, completionTime;
        public double penalty;
        public List<String> droneIds = new ArrayList<>();
    }

    public static class Mission {
        public String id;
        public String size;
        /** The drone type this mission's tasks do not use. */
        public String missingType;
        public List<String> types = new ArrayList<>();
        public Pt center;
        public double radius;
        public double arrivalTime;
        /** waiting (no drones sent yet), active, completed; unfinished missions become failed when the game ends. */
        public String status = "waiting";
        public Double dispatchTime, completionTime;
        public boolean discoveryRolled;
        public List<Task> tasks = new ArrayList<>();
        public double penalty;
        public int points;
        /** Finish time of the current tactical plan, if every task is staffed; null otherwise. */
        public Double projectedFinish;
        public List<String> planProblems = new ArrayList<>();

        public Task task(String id) {
            for (Task t : tasks) if (t.id.equals(id)) return t;
            return null;
        }

        public boolean allDone() {
            for (Task t : tasks) if (!"completed".equals(t.status)) return false;
            return true;
        }
    }

    public static class Request {
        public String id;
        public String missionId;
        public String taskId;
        public String type;
        public int count;
        public int sent;
        /** open, answered, cancelled. */
        public String status = "open";
        public double createdAt;
        public Double answeredAt;
        public List<String> droneIds = new ArrayList<>();
    }

    public static class Ping {
        public double t;
        public String role;
        public String text;
    }

    /** One forecast phase: how busy it is and what kinds of mission it favours. */
    public static class Phase {
        public double start, end;
        public double intensity;
        public Map<String, Double> sizeWeights = new LinkedHashMap<>();
        public Map<String, Double> missingWeights = new LinkedHashMap<>();
    }

    public static class Score {
        public int points;
        public int bonus;
        public double penalty;
        public int tasksCompleted, tasksFailed, discovered, discoveredOnTime;
        public int missionsCompleted;
        public long total() { return Math.round(points + bonus - penalty); }
    }
}
