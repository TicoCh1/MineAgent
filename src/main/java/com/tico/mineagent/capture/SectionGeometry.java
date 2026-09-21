package com.tico.mineagent.capture;

import java.util.*;
import net.minecraft.world.phys.Vec3;

/** Polygon clipping and even-odd planar filling for private capture meshes. No world edits. */
public final class SectionGeometry {
    private static final double EPS = 1e-6;
    public record Vertex(Vec3 position, double u, double v, double r, double g, double b, double a) {
        public Vertex lerp(Vertex other, double t) {
            return new Vertex(position.lerp(other.position, t), u+(other.u-u)*t, v+(other.v-v)*t,
                    r+(other.r-r)*t, g+(other.g-g)*t, b+(other.b-b)*t, a+(other.a-a)*t);
        }
    }
    public record Segment(Vec3 a, Vec3 b) {}
    public record Cut(List<Vertex> polygon, List<Segment> edges) {}
    public record Fill(List<Vec3> triangles, boolean open) {}
    private SectionGeometry() {}

    public static Cut clip(List<Vertex> polygon, Vec3 point, Vec3 normal) {
        List<Vertex> out = new ArrayList<>();
        List<Vec3> crossing = new ArrayList<>();
        if (polygon.isEmpty()) return new Cut(out, List.of());
        Vertex a = polygon.getLast();
        double da = a.position.subtract(point).dot(normal);
        boolean hasPositive = false, hasNegative = false;
        for (Vertex b : polygon) {
            double db = b.position.subtract(point).dot(normal);
            hasPositive |= db > EPS; hasNegative |= db < -EPS;
            if ((da >= 0) != (db >= 0)) {
                Vertex v = a.lerp(b, da/(da-db));
                out.add(v); crossing.add(v.position);
            }
            if (db >= 0) out.add(b);
            a=b; da=db;
        }
        // A coplanar face is already a surface; do not duplicate it as a cap.
        List<Segment> edges = new ArrayList<>();
        if (hasPositive && hasNegative && crossing.size() == 2 && crossing.get(0).distanceToSqr(crossing.get(1)) > EPS*EPS)
            edges.add(new Segment(crossing.get(0), crossing.get(1)));
        return new Cut(out, edges);
    }

    /** Horizontal slabs between every endpoint fill concave loops and holes without a convex-hull shortcut. */
    public static Fill fill(List<Segment> input, Vec3 point, Vec3 normal) {
        Vec3 n = normal.normalize();
        Vec3 u = n.cross(Math.abs(n.y) < .9 ? new Vec3(0,1,0) : new Vec3(1,0,0)).normalize();
        Vec3 v = n.cross(u);
        List<double[]> edges = new ArrayList<>();
        List<Vec3> endpoints = new ArrayList<>();
        for (Segment s : input) {
            if (s.a.distanceToSqr(s.b) < EPS*EPS) continue;
            // Duplicate coplanar model faces are common. Keep one geometric edge.
            boolean duplicate=false;
            for (int i=0;i<endpoints.size();i+=2) if ((near(s.a,endpoints.get(i)) && near(s.b,endpoints.get(i+1))) || (near(s.b,endpoints.get(i)) && near(s.a,endpoints.get(i+1)))) { duplicate=true; break; }
            if (duplicate) continue;
            endpoints.add(s.a); endpoints.add(s.b);
            Vec3 a=s.a.subtract(point), b=s.b.subtract(point);
            edges.add(new double[]{a.dot(u),a.dot(v),b.dot(u),b.dot(v)});
        }
        boolean open=false;
        for (Vec3 p : endpoints) {
            int degree=0; for (Vec3 q : endpoints) if (near(p,q)) degree++;
            if ((degree & 1) != 0) open=true;
        }
        // Do not invent a filled solid for genuinely open geometry (e.g. plants).
        if (open) return new Fill(List.of(),true);
        TreeSet<Double> levels=new TreeSet<>();
        for (double[] e:edges) { levels.add(e[1]); levels.add(e[3]); }
        List<Double> ys=new ArrayList<>(levels);
        List<Vec3> triangles=new ArrayList<>();
        for (int j=1;j<ys.size();j++) {
            double lo=ys.get(j-1), hi=ys.get(j), mid=(lo+hi)*.5;
            if (hi-lo < EPS) continue;
            List<double[]> active=new ArrayList<>();
            for (double[] e:edges) if (mid>Math.min(e[1],e[3]) && mid<Math.max(e[1],e[3])) active.add(e);
            active.sort(Comparator.comparingDouble(e -> xAt(e,mid)));
            if ((active.size() & 1) != 0) return new Fill(List.of(),true);
            for (int i=0;i<active.size();i+=2) {
                double[] left=active.get(i),right=active.get(i+1);
                Vec3 a=plane(point,u,v,xAt(left,lo),lo), b=plane(point,u,v,xAt(right,lo),lo);
                Vec3 c=plane(point,u,v,xAt(right,hi),hi), d=plane(point,u,v,xAt(left,hi),hi);
                Collections.addAll(triangles,a,b,c,a,c,d);
            }
        }
        return new Fill(triangles,false);
    }
    private static boolean near(Vec3 a,Vec3 b) { return a.distanceToSqr(b)<EPS*EPS; }
    private static double xAt(double[] e,double y) { return e[0]+(e[2]-e[0])*(y-e[1])/(e[3]-e[1]); }
    private static Vec3 plane(Vec3 p,Vec3 u,Vec3 v,double x,double y) { return p.add(u.scale(x)).add(v.scale(y)); }
}
