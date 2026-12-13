package dev.axion.render;

import dev.axion.api.vehicle.BodyView;
import java.util.Objects;

/**
 * Un corps lu dans une trame (ADR-204 D5) : la vue typée que {@code VehicleView.body} rend, calculée comme les sources
 * {@code body.*}. Logique pure ; ce qui n'est pas connu de ce côté vaut {@code NaN}, et {@code false} pour un drapeau.
 *
 * @param name son nom dans {@code bodies}, vide pour un corps racine sans nom
 * @param body son état dans la trame
 */
record BodyReading(String name, Motion.Body body) implements BodyView {

    private static final double[] UNKNOWN = {Double.NaN, Double.NaN, Double.NaN};

    BodyReading {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(body, "body");
    }

    @Override
    public double[] position() {
        return body.position() == null ? UNKNOWN.clone() : body.position().clone();
    }

    @Override
    public double[] rotation() {
        float[] q = body.rotation();
        return q == null ? new double[] {Double.NaN, Double.NaN, Double.NaN, Double.NaN}
                : new double[] {q[0], q[1], q[2], q[3]};
    }

    @Override
    public double yaw() {
        return body.rotation() == null ? Double.NaN : Motion.yaw(body.rotation());
    }

    @Override
    public double pitch() {
        return body.rotation() == null ? Double.NaN : Motion.pitch(body.rotation());
    }

    @Override
    public double roll() {
        return body.rotation() == null ? Double.NaN : Motion.roll(body.rotation());
    }

    @Override
    public double[] velocity() {
        return world(body.linear());
    }

    @Override
    public double[] localVelocity() {
        return local(body.linear());
    }

    @Override
    public double[] angularVelocity() {
        return world(body.angular());
    }

    @Override
    public double[] localAngularVelocity() {
        return local(body.angular());
    }

    @Override
    public double altitude() {
        return body.position() == null ? Double.NaN : body.position()[1];
    }

    @Override
    public boolean onGround() {
        return body.onGround() > 0.5f;
    }

    @Override
    public boolean inFluid() {
        return body.inFluid() > 0.5f;
    }

    @Override
    public double immersion() {
        return body.immersion();
    }

    private static double[] world(float[] v) {
        return v == null ? UNKNOWN.clone() : new double[] {v[0], v[1], v[2]};
    }

    private double[] local(float[] v) {
        return v == null || body.rotation() == null ? UNKNOWN.clone() : Motion.toLocal(body.rotation(), v);
    }
}
