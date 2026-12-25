package com.cocos.game;

import java.io.IOException;

public final class Rm64MenuAudioOwnershipTest {
    private static final class Output implements Rm64MenuAudioController.Output {
        int starts, stops;
        boolean rejectRelease;
        public void prepare(long generation) {}
        public void start(long generation) { starts++; }
        public void stop() throws IOException {
            stops++;
            if (rejectRelease) throw new IOException("release rejected");
        }
        public void cue(int key) {}
        public void stopCues() {}
        public void abandonFocus() {}
    }

    public static void main(String[] args) {
        Output output = new Output();
        Rm64MenuAudioController controller = new Rm64MenuAudioController(output);
        controller.sync(true, true, true, true, true);
        long menuGeneration = controller.generation;
        controller.prepared(menuGeneration);
        if (output.starts != 1) throw new AssertionError("expected active menu audio");

        output.rejectRelease = true;
        try {
            controller.retireForGameplay(true, true, true, true);
            throw new AssertionError("opened gameplay without retiring the menu");
        } catch (IllegalStateException expected) {
            if (!expected.getMessage().contains("release rejected")) throw expected;
        }
        controller.prepared(menuGeneration);
        if (!controller.blocked || output.starts != 1 || output.stops != 1) {
            throw new AssertionError("failed release reopened a stale menu generation");
        }

        output.rejectRelease = false;
        controller.retireForGameplay(true, true, true, true);
        if (controller.blocked || !"stopped".equals(controller.music) || output.stops != 2) {
            throw new AssertionError("new gameplay request did not retire the previous owner");
        }
        controller.sync(true, true, true, true, true);
        long reopened = controller.generation;
        controller.prepared(reopened);
        controller.sync(true, true, true, true, true);
        if (output.starts != 2 || reopened != controller.generation) {
            throw new AssertionError("menu return must resume once and keep one owner across menu pages");
        }
        controller.sync(true, false, false, true, true);
        controller.prepared(reopened);
        if (!"stopped".equals(controller.music) || output.starts != 2) {
            throw new AssertionError("background menu must retire its player and reject callbacks");
        }
        System.out.println("PASS_MENU_AUDIO_OWNERSHIP");
    }
}
