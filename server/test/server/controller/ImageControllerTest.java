package server.controller;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import server.Simulator;
import server.model.target.AdjustableTarget;
import server.model.target.Target;

import static org.junit.jupiter.api.Assertions.*;

class ImageControllerTest {

    @BeforeAll
    static void json() {
        tool.GsonUtils.create();     // as the server does when it starts
    }

    @Test
    void twoScansInTheSameTickBothArrive() {
        Simulator sim = new Simulator();
        for (int i = 0; i < 2; i++) {
            Target t = sim.getTargetController().addTarget(50.93 + i, -1.41, Target.ADJUSTABLE);
            ((AdjustableTarget) t).setFilenames("low" + i + ".png", "high" + i + ".png");
            sim.getImageController().takeImage(t, false);
        }
        sim.getState().setTime(10);
        for (int i = 0; i < 3; i++) sim.getImageController().checkForImages();
        assertEquals(2, sim.getState().getStoredImages().size());
    }
}
