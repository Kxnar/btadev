package dev.btadev;

import static dev.btadev.World.*;

import com.google.gson.JsonObject;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.render.camera.EntityCameraFirstPerson;

public final class View {
    private static final java.util.List<Highlight> highlights = new java.util.ArrayList<>();

    private record Highlight(
            net.minecraft.core.world.pos.TilePos pos, net.minecraft.core.entity.Entity entity, long end) {}

    public static void outline(float t) {
        if (highlights.isEmpty() || !loaded()) return;
        highlights.removeIf(h -> h.end < CaptureClock.now() || (h.entity != null && h.entity.isRemoved()));
        var eye = mc.activeCamera;
        net.minecraft.client.render.renderer.GLRenderer.pushFrame();
        try {
            net.minecraft.client.render.renderer.GLRenderer.setShader(
                    net.minecraft.client.render.renderer.Shaders.LINES);
            net.minecraft.client.render.renderer.GLRenderer.setLineWidth(2);
            net.minecraft.client.render.renderer.GLRenderer.setColor4f(1f, .75f, .1f, 1f);
            for (var h : highlights) {
                if (h.entity != null) mc.renderGlobal.drawInterpolatedEntityBoundingBox(h.entity, h.entity.bb, eye, t);
                else {
                    var a = h.pos;
                    double x = a.x() - eye.getX(t), y = a.y() - eye.getY(t), z = a.z() - eye.getZ(t);
                    mc.renderGlobal.drawOutlinedBoundingBox(new org.joml.primitives.AABBd(
                            x - .005, y - .005, z - .005, x + 1.005, y + 1.005, z + 1.005));
                }
            }
        } finally {
            net.minecraft.client.render.renderer.GLRenderer.popFrame();
        }
    }

    private static final class Camera extends EntityCameraFirstPerson {
        double x, y, z, yaw, pitch;

        Camera() {
            super(World.mc, World.mc.thePlayer);
        }

        public double getX(float t) {
            return x;
        }

        public double getY(float t) {
            return y;
        }

        public double getZ(float t) {
            return z;
        }

        public double getXRot(float t) {
            return pitch;
        }

        public double getYRot(float t) {
            return yaw;
        }

        public boolean showPlayer() {
            return true;
        }
    }

    private static Camera camera;
    private static long begin, expiry, boxes, borders;
    private static double radius, speed, duration;
    private static double[] from, to;

    static void frame() {
        long now = CaptureClock.now();
        if (boxes != 0 && now >= boxes) {
            GameSettings.SHOW_COLLISION_BOXES.value = false;
            boxes = 0;
        }
        if (borders != 0 && now >= borders) {
            GameSettings.SHOW_CHUNK_BORDERS.value = false;
            borders = 0;
        }
        if (camera == null) return;
        if (now >= expiry || camera.mob != mc.thePlayer) {
            if (loaded()) mc.activeCamera = new EntityCameraFirstPerson(mc, mc.thePlayer);
            camera = null;
            return;
        }
        double seconds = (now - begin) / 1e9;
        double t = duration > 0 ? Math.min(1, seconds / duration) : 1;
        camera.yaw = from[3] + (to[3] - from[3]) * t + seconds * speed;
        camera.pitch = from[4] + (to[4] - from[4]) * t;
        double yaw = Math.toRadians(camera.yaw), pitch = Math.toRadians(camera.pitch);
        camera.x = from[0] + (to[0] - from[0]) * t + radius * Math.sin(yaw) * Math.cos(pitch);
        camera.y = from[1] + (to[1] - from[1]) * t + radius * Math.sin(pitch);
        camera.z = from[2] + (to[2] - from[2]) * t - radius * Math.cos(yaw) * Math.cos(pitch);
        mc.activeCamera = camera;
    }

    static JsonObject set(Args a, String action) {
        long now = CaptureClock.now();
        long end = now + (long) (a.number("seconds", .01, 3600, 60) * 1e9);
        switch (action) {
            case "orbit", "pose" -> {
                var old = mc.activeCamera;
                from = new double[] {old.getX(), old.getY(), old.getZ(), old.getYRot(), old.getXRot()};
                boolean orbit = action.equals("orbit");
                double[] at = a.position(orbit ? "pos" : "at");
                if (orbit) for (int i = 0; i < 3; i++) at[i] += .5;
                to = new double[] {
                    at[0], at[1], at[2], a.number("yaw", -36000, 36000, 0), a.number("pitch", -90, 90, orbit ? 25 : 0)
                };
                speed = orbit ? a.number("speed", -360, 360, 20) : 0;
                radius = orbit ? a.number("distance", .1, 256, 5) : 0;
                duration = a.number("over", 0, 3600, 0);
                camera = new Camera();
                begin = now;
                expiry = end;
            }
            case "highlight" -> {
                if (highlights.size() >= 128) throw Failure.badRequest("clear existing highlights first");
                highlights.add(
                        a.has("uuid")
                                ? new Highlight(null, Reads.find(a.string("uuid")), end)
                                : new Highlight(a.pos("pos"), null, end));
            }
            case "clear_highlights" -> highlights.clear();
            case "camera_reset" -> expiry = 0;
            case "hitboxes" -> {
                GameSettings.SHOW_COLLISION_BOXES.value = a.flag("on", true);
                boxes = end;
            }
            case "chunk_borders" -> {
                GameSettings.SHOW_CHUNK_BORDERS.value = a.flag("on", true);
                borders = end;
            }
            default -> throw Failure.badRequest("unsupported view " + action);
        }
        frame();
        return json("action", action);
    }
}
