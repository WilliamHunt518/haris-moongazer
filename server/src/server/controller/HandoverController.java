package server.controller;

import server.Simulator;
import server.handover.Ground;
import server.handover.HandoverEngine;
import server.handover.HandoverEngine.Drone;
import server.model.Coordinate;
import server.model.agents.Agent;
import server.model.agents.AgentVirtual;
import server.model.agents.Hub;
import tool.GsonUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Runs a handover mission (docs/handover.md): the scenario's "handover" block and the {@link HandoverEngine} made from it.
 * The engine says where the drones are and this puts HARIS's agents there, so that everything else in HARIS, and the 3D
 * companion, sees them. A drone that the operator flies by hand goes the other way round: {@link HandFlightController}
 * moves it, and the engine is told.
 */
public class HandoverController extends AbstractController {
    private volatile HandoverEngine engine;
    private String token;              // of the flight, while the operator has the pilot's seat

    public HandoverController(Simulator simulator) {
        super(simulator, HandoverController.class.getName());
    }

    /** @param block the scenario's "handover", or null for a mission without */
    public synchronized void configure(Object block) {
        engine = null;
        token = null;
        if (!(block instanceof Map<?, ?> config)) return;
        try {
            Object geo = GsonUtils.fromJson(GsonUtils.readFile("web/" + simulator.getState().getTerrainFile()));
            String file = String.valueOf(((Map<?, ?>) ((Map<?, ?>) geo).get("haris")).get("heights"));
            Ground ground = Ground.read(GsonUtils.fromJson(GsonUtils.readFile("web/" + simulator.getState().getTerrainFile().replaceAll("[^/]*$", "") + file)));
            List<String> ids = new ArrayList<>();
            String helicopter = null;
            for (Agent a : simulator.getState().getAgents())
                if ("helicopter".equals(a.getCraft())) helicopter = a.getId(); else if (!(a instanceof Hub)) ids.add(a.getId());
            int wanted = ((List<?>) config.get("drones")).size();
            if (ids.size() != wanted) throw new IllegalArgumentException("the scenario has " + ids.size() + " drones and the handover block " + wanted);
            if (helicopter != null) ids.add(helicopter);
            HandoverEngine e = new HandoverEngine(config, ground, ids);
            e.log(line -> LOGGER.info(simulator.getState().getTime() + "; " + line));
            engine = e;
            place(e, 1);
        } catch (Exception e) {
            LOGGER.severe("The handover block of the scenario can't be used: " + e);
        }
    }

    /** Each tick, before the drones move. */
    public synchronized void tick(double dt) {
        HandoverEngine e = engine;
        if (e == null) return;
        HandFlightController flights = simulator.getHandFlightController();
        for (Drone d : e.drones()) {
            if (!e.byHand(d.id)) continue;
            Agent a = simulator.getState().getAgent(d.id);
            if (token != null && !flights.isFlying(a)) {
                // The page is gone, or HARIS ended the flight: the agent takes the seat back
                token = null;
                e.back("pilot", null, null);
                continue;
            }
            Coordinate c = a.getCoordinate();
            e.flown(d.id, e.ground().x(c.getLongitude()), e.ground().y(c.getLatitude()), a.getAltitude(), a.getHeading());
        }
        e.step(dt);
        place(e, dt);
    }

    private void place(HandoverEngine e, double dt) {
        for (Drone d : e.drones()) if (!e.byHand(d.id)) place(e, d, dt);
        if (e.helicopter() != null) place(e, e.helicopter(), dt);
    }

    private void place(HandoverEngine e, Drone d, double dt) {
        Agent a = simulator.getState().getAgent(d.id);
        if (a == null) return;
        a.setCoordinate(new Coordinate(e.ground().latitude(d.y), e.ground().longitude(d.x)));
        a.setAltitude(d.h);
        a.setHeading(d.heading);
        a.setBattery(d.battery);
    }

    /** Whether the engine moves this drone, so that HARIS's own way of moving it is left out. */
    public boolean moves(AgentVirtual a) {
        return engine != null;
    }

    public Map<String, Object> state() throws CompanionController.Refused {
        Map<String, Object> m = need().state();
        m.put("running", simulator.getState().isInProgress());
        m.put("speed", simulator.getState().getSimSpeed());
        m.put("terrain", simulator.getState().getTerrainFile());
        m.put("companion", simulator.getCompanionController().isConnected());
        return m;
    }

    private HandoverEngine need() throws CompanionController.Refused {
        HandoverEngine e = engine;
        if (e == null) throw new CompanionController.Refused(409, "This mission has no handovers");
        return e;
    }

    /** Something the operator does. The engine's refusals become the page's messages. */
    public Map<String, Object> act(Consumer<HandoverEngine> what) throws CompanionController.Refused {
        try {
            what.accept(need());
            return Map.of("ok", true);
        } catch (HandoverEngine.Refused e) {
            throw new CompanionController.Refused(409, e.getMessage());
        }
    }

    /** Taking the pilot's seat starts a flight as well; its token goes with the sticks ({@code POST /flight/stick}). */
    public synchronized Map<String, Object> take(String seat, String drone) throws CompanionController.Refused {
        if (!"pilot".equals(seat)) return act(e -> e.take(seat, null));
        HandoverEngine e = need();
        act(k -> k.brief("pilot", drone == null ? k.pilotDrone() : drone));
        Map<String, Object> flight;
        try {
            flight = simulator.getHandFlightController().take(e.pilotDrone());
        } catch (CompanionController.Refused why) {
            e.leaveBrief();
            throw why;
        }
        try {
            act(k -> k.take("pilot", null));
        } catch (CompanionController.Refused why) {
            simulator.getHandFlightController().giveBack(String.valueOf(flight.get("token")));
            e.leaveBrief();
            throw why;
        }
        token = String.valueOf(flight.get("token"));
        return new LinkedHashMap<>(flight);
    }

    public synchronized Map<String, Object> back(String seat, String pattern, String note) throws CompanionController.Refused {
        if ("pilot".equals(seat) && token != null) {
            String t = token;
            token = null;
            try {
                simulator.getHandFlightController().giveBack(t);
            } catch (CompanionController.Refused e) {
                // it had ended already
            }
        }
        return act(e -> e.back(seat, pattern, note));
    }
}
