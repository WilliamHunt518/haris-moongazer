package server.controller;

import server.HostedMode;
import server.Simulator;
import server.controller.handler.*;
import tool.MapsKey;
import tool.HttpServer;
import tool.HttpServer.*;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.logging.FileHandler;
import java.util.logging.Logger;

/**
 * Controller for the connection. This is important as it holds the httpserver and deals with the rest handlers etc
 * @author Feng Wu
 */
/* Edited by Will */
public class ConnectionController extends AbstractController {

    private HttpServer httpserver;
    private static final PlaceBuilder PLACES = new PlaceBuilder("web");     // outlives a restart of the mission, as a build may

    private Logger LOGGER = Logger.getLogger(ConnectionController.class.getName());

    public ConnectionController(Simulator simulator) {
        super(simulator, ConnectionController.class.getName());
    }

    public void init(int port, String webRef) {
        httpserver = new HttpServer(port);
        //LOGGER.info("Server port: " + port);

        final VirtualHost host = httpserver.getVirtualHost(null);
        host.setAllowGeneratedIndex(!HostedMode.enabled());

        try {
            final File dir = new File(webRef);
            if (!dir.canRead())
                throw new IOException(dir.getAbsolutePath() + " cannot read.");
            LOGGER.info("Server home: " + dir);

            host.addContext("/", new ContextHandler() {
                ContextHandler fileHandler = new FileContextHandler(dir, "/");

                @Override
                public int serve(Request req, Response resp) throws IOException {
                    resp.getHeaders().add("Cache-Control", "no-cache, no-store, private, max-age=0");
                    resp.getHeaders().add("Content-Language", "en");
                    resp.getHeaders().add("Pragma", "no-cache");
                    resp.getHeaders().add("Expires", "0");

                    //Hosted demo: refuse the endpoints that drive real drones or write files
                    if (HostedMode.isBlocked(req.getPath())) {
                        resp.sendError(403, "Not available in the online demo");
                        return 0;
                    }

                    //Attempt to handle as endpoint
                    if (handleEndpoint(req, resp))
                        return 200;

                    //HTML pages get the Maps key substituted at serve time (see tool.MapsKey)
                    File page = new File(dir, req.getPath()).getCanonicalFile();
                    if (page.getPath().startsWith(dir.getCanonicalPath()) && MapsKey.isHtml(page)) {
                        MapsKey.serveHtml(page, resp);
                        return 0;
                    }

                    //If not endpoint then handle as file request.
                    return fileHandler.serve(req, resp);
                }
            });

            RestHandlerFactory.unregisterAllHandlers();
            RestHandlerFactory.registerRestHandler(new RootHandler("/", this.simulator));
            RestHandlerFactory.registerRestHandler(new AgentHandler("/agents", this.simulator));
            RestHandlerFactory.registerRestHandler(new TaskHandler("/tasks", this.simulator));
            RestHandlerFactory.registerRestHandler(new TargetHandler("/targets", this.simulator));
            RestHandlerFactory.registerRestHandler(new AllocationHandler("/allocation", this.simulator));
            RestHandlerFactory.registerRestHandler(new ModeHandler("/mode", this.simulator));
            RestHandlerFactory.registerRestHandler(new VisualizerHandler("/visualizer", this.simulator));
            RestHandlerFactory.registerRestHandler(new ReviewHandler("/review", this.simulator));
            RestHandlerFactory.registerRestHandler(new PresetHandler("/preset", this.simulator));
            RestHandlerFactory.registerRestHandler(new StratTacHandler("/strattac", this.simulator));
            RestHandlerFactory.registerRestHandler(new FeedHandler("/feeds", this.simulator));
            RestHandlerFactory.registerRestHandler(new CompanionHandler("/companion", this.simulator));
            RestHandlerFactory.registerRestHandler(new HandFlightHandler("/flight", this.simulator));
            RestHandlerFactory.registerRestHandler(new HandoverHandler("/handover", this.simulator));
            RestHandlerFactory.registerRestHandler(new ReplayHandler("/recordings", this.simulator));
            RestHandlerFactory.registerRestHandler(new VehicleHandler("/vehicles", this.simulator));
            RestHandlerFactory.registerRestHandler(new FleetHandler("/fleet", this.simulator));
            RestHandlerFactory.registerRestHandler(new MissionHandler("/mission", this.simulator));
            RestHandlerFactory.registerRestHandler(new WeatherHandler("/weather", this.simulator));
            RestHandlerFactory.registerRestHandler(new PlaceHandler("/places", this.simulator, PLACES));
            RestHandlerFactory.registerRestHandler(new RangeHandler("/range", this.simulator));
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void init(int port) {
        httpserver = new HttpServer(port);
        LOGGER.info(String.format("%s; SVPRT; Server port; %s;", Simulator.instance.getState().getTime(), port));

        final VirtualHost host = httpserver.getVirtualHost(null);
        host.setAllowGeneratedIndex(!HostedMode.enabled());

        try {
            final File dir = new File("web/");
            if (!dir.canRead())
                throw new IOException(dir + " cannot read.");
            LOGGER.info(String.format("%s; SVHM; Server home; %s;", Simulator.instance.getState().getTime(), dir));

            host.addContext("/", new ContextHandler() {
                ContextHandler fileHandler = new FileContextHandler(dir, "/");

                @Override
                public int serve(Request req, Response resp) throws IOException {
                    resp.getHeaders().add("Cache-Control", "no-cache, no-store, private, max-age=0");
                    resp.getHeaders().add("Content-Language", "en");
                    resp.getHeaders().add("Pragma", "no-cache");
                    resp.getHeaders().add("Expires", "0");

                    //Hosted demo: refuse the endpoints that drive real drones or write files
                    if (HostedMode.isBlocked(req.getPath())) {
                        resp.sendError(403, "Not available in the online demo");
                        return 0;
                    }

                    //Attempt to handle as endpoint
                    if (handleEndpoint(req, resp))
                        return 200;

                    //HTML pages get the Maps key substituted at serve time (see tool.MapsKey)
                    File page = new File(dir, req.getPath()).getCanonicalFile();
                    if (page.getPath().startsWith(dir.getCanonicalPath()) && MapsKey.isHtml(page)) {
                        MapsKey.serveHtml(page, resp);
                        return 0;
                    }

                    //If not endpoint then handle as file request.
                    return fileHandler.serve(req, resp);
                }
            });

            RestHandlerFactory.unregisterAllHandlers();
            RestHandlerFactory.registerRestHandler(new RootHandler("/", this.simulator));
            RestHandlerFactory.registerRestHandler(new AgentHandler("/agents", this.simulator));
            RestHandlerFactory.registerRestHandler(new TaskHandler("/tasks", this.simulator));
            RestHandlerFactory.registerRestHandler(new TargetHandler("/targets", this.simulator));
            RestHandlerFactory.registerRestHandler(new AllocationHandler("/allocation", this.simulator));
            RestHandlerFactory.registerRestHandler(new ModeHandler("/mode", this.simulator));
            RestHandlerFactory.registerRestHandler(new VisualizerHandler("/visualizer", this.simulator));
            RestHandlerFactory.registerRestHandler(new ReviewHandler("/review", this.simulator));
            RestHandlerFactory.registerRestHandler(new PresetHandler("/preset", this.simulator));
            RestHandlerFactory.registerRestHandler(new UIHandler("/ui", this.simulator));
            RestHandlerFactory.registerRestHandler(new StratTacHandler("/strattac", this.simulator));
            RestHandlerFactory.registerRestHandler(new FeedHandler("/feeds", this.simulator));
            RestHandlerFactory.registerRestHandler(new CompanionHandler("/companion", this.simulator));
            RestHandlerFactory.registerRestHandler(new HandFlightHandler("/flight", this.simulator));
            RestHandlerFactory.registerRestHandler(new HandoverHandler("/handover", this.simulator));
            RestHandlerFactory.registerRestHandler(new ReplayHandler("/recordings", this.simulator));
            RestHandlerFactory.registerRestHandler(new VehicleHandler("/vehicles", this.simulator));
            RestHandlerFactory.registerRestHandler(new FleetHandler("/fleet", this.simulator));
            RestHandlerFactory.registerRestHandler(new MissionHandler("/mission", this.simulator));
            RestHandlerFactory.registerRestHandler(new WeatherHandler("/weather", this.simulator));
            RestHandlerFactory.registerRestHandler(new PlaceHandler("/places", this.simulator, PLACES));
            RestHandlerFactory.registerRestHandler(new RangeHandler("/range", this.simulator));
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    /**
     * Handle a request using the registered RestHandlers.
     * @return True if request was handled by the REST endpoint handlers(successfully or not)
     *    or false if no REST handlers were able to process the request.
     */
    private boolean handleEndpoint(Request req, Response resp) throws IOException {
        RestHandler restHandler = getHandlerForPath(req.getPath());
        try {
            restHandler.handle(req, resp);
        } catch (UnregisteredPathException e) {
            //Report error for missing path in non root handlers ONLY.
            //Missing path in root handler means it's probably a request for the file context
            // so don't need to report error.
            if(!(restHandler instanceof RootHandler))
                LOGGER.info(String.format("%s; HNDUN; Unable to handle request using handler for %s - unregistered path %s . %s", Simulator.instance.getState().getTime(), restHandler.getHandlerName(), req.getPath(), e.getMessage()));
            return false;
        }

        return true;
    }

    public void start() {
        if (httpserver != null) {
            try {
                httpserver.start();
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    public void stop() {
        if (httpserver != null) {
            httpserver.stop();
        }
    }

    /**
     * Get a handler for the given path.
     * Recursively iterates backwards through /'s until handler is found.
     */
    private RestHandler getHandlerForPath(String path) {
        if (path == null || path.equals(""))
            return RestHandlerFactory.getRestHandler("/");

        RestHandler handler = RestHandlerFactory.getRestHandler(path);
        if (handler != null)
            return handler;
        return getHandlerForPath(path.substring(0, path.lastIndexOf("/")));
    }

}
