package com.tico.mineagent.geometry.mesh;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import com.tico.mineagent.geometry.mesh.MeshData.Point;
import com.tico.mineagent.geometry.mesh.MeshData.Face;

/** Bounded triangle BVH for occupancy, shell distance and textured surface sampling.
 * Geometry-query architecture follows MoreScript's voxel_lib and MeshColorSampler;
 * this Java backend removes native/client dependencies and deduplicates shared-edge ray hits.
 */
public final class MeshVolume {
    private final MeshData mesh;
    private final Node root;
    private final double[] hits;
    private int hitCount;
    private int queries;
    private final long deadline=System.nanoTime()+8_000_000_000L;
    private static final Point RAY=new Point(1,.3713906763541037,.529113398384673);
    private record Node(Point min,Point max,Node left,Node right,int[] faces) {}
    public MeshVolume(MeshData mesh) {
        this.mesh=mesh;hits=new double[mesh.faces().size()];
        List<Integer> ids=new ArrayList<>();for(int i=0;i<mesh.faces().size();i++) ids.add(i);
        root=build(ids);
    }
    private Node build(List<Integer> ids) {
        double[] lo={Double.MAX_VALUE,Double.MAX_VALUE,Double.MAX_VALUE},hi={-Double.MAX_VALUE,-Double.MAX_VALUE,-Double.MAX_VALUE};
        for(int id:ids) { Face f=mesh.faces().get(id);for(int i:new int[]{f.a(),f.b(),f.c()}) {Point p=mesh.vertices().get(i);for(int k=0;k<3;k++){double v=axis(p,k);lo[k]=Math.min(lo[k],v);hi[k]=Math.max(hi[k],v);}} }
        Point min=new Point(lo[0],lo[1],lo[2]),max=new Point(hi[0],hi[1],hi[2]);
        if(ids.size()<=8) return new Node(min,max,null,null,ids.stream().mapToInt(i->i).toArray());
        int axis=hi[0]-lo[0]>hi[1]-lo[1]?0:1;if(hi[2]-lo[2]>hi[axis]-lo[axis])axis=2;final int split=axis;
        ids.sort(Comparator.comparingDouble(i->{Face f=mesh.faces().get(i);return axis(mesh.vertices().get(f.a()),split)+axis(mesh.vertices().get(f.b()),split)+axis(mesh.vertices().get(f.c()),split);}));
        int mid=ids.size()/2;return new Node(min,max,build(new ArrayList<>(ids.subList(0,mid))),build(new ArrayList<>(ids.subList(mid,ids.size()))),null);
    }
    public boolean contains(double x,double y,double z,double shell) {
        if((++queries&1023)==0&&(Thread.currentThread().isInterrupted()||System.nanoTime()>deadline))
            throw new IllegalArgumentException("Mesh sampling exceeded its time budget; no mesh blocks were applied. Reduce dimensions/resolution or split the mesh.");
        if(x<root.min.x()||x>root.max.x()||y<root.min.y()||y>root.max.y()||z<root.min.z()||z>root.max.z())return false;
        Point p=new Point(x,y,z);hitCount=0;intersect(root,p);
        Arrays.sort(hits,0,hitCount);int unique=0;double last=-1;
        for(int i=0;i<hitCount;i++) if(last<0||Math.abs(hits[i]-last)>1e-8) {unique++;last=hits[i];}
        if((unique&1)==0)return false;
        return shell<=0||nearest(p).distance<=shell*shell;
    }
    private void intersect(Node n,Point p) {
        double min=0,max=Double.MAX_VALUE;
        for(int i=0;i<3;i++) {double a=(axis(n.min,i)-axis(p,i))/axis(RAY,i),b=(axis(n.max,i)-axis(p,i))/axis(RAY,i);min=Math.max(min,a);max=Math.min(max,b);}
        if(max<min)return;
        if(n.faces==null){intersect(n.left,p);intersect(n.right,p);return;}
        for(int id:n.faces) {
            Face f=mesh.faces().get(id);Point a=mesh.vertices().get(f.a()),e1=mesh.vertices().get(f.b()).sub(a),e2=mesh.vertices().get(f.c()).sub(a);
            Point h=RAY.cross(e2);double det=e1.dot(h);if(Math.abs(det)<1e-12)continue;
            Point s=p.sub(a);double u=s.dot(h)/det;if(u< -1e-10||u>1+1e-10)continue;
            Point q=s.cross(e1);double v=RAY.dot(q)/det;if(v< -1e-10||u+v>1+1e-10)continue;
            double t=e2.dot(q)/det;if(t>1e-9)hits[hitCount++]=t;
        }
    }
    public int color(double x,double y,double z) { Hit h=nearest(new Point(x,y,z));return h.face<0?-1:mesh.faces().get(h.face).color(h.u,h.v,h.w); }
    private static final class Hit { double distance=Double.MAX_VALUE,u,v,w;int face=-1; }
    private Hit nearest(Point p) {Hit h=new Hit();nearest(root,p,h);return h;}
    private void nearest(Node n,Point p,Hit best) {
        double d=0;for(int i=0;i<3;i++){double a=Math.max(axis(n.min,i)-axis(p,i),Math.max(0,axis(p,i)-axis(n.max,i)));d+=a*a;}if(d>best.distance)return;
        if(n.faces==null){nearest(n.left,p,best);nearest(n.right,p,best);return;}
        for(int id:n.faces){Face f=mesh.faces().get(id);closest(p,mesh.vertices().get(f.a()),mesh.vertices().get(f.b()),mesh.vertices().get(f.c()),id,best);}
    }
    private static void closest(Point p,Point a,Point b,Point c,int id,Hit h) {
        Point ab=b.sub(a),ac=c.sub(a),ap=p.sub(a);double d1=ab.dot(ap),d2=ac.dot(ap);
        if(d1<=0&&d2<=0){accept(p,a,id,1,0,0,h);return;}
        Point bp=p.sub(b);double d3=ab.dot(bp),d4=ac.dot(bp);
        if(d3>=0&&d4<=d3){accept(p,b,id,0,1,0,h);return;}
        double vc=d1*d4-d3*d2;
        if(vc<=0&&d1>=0&&d3<=0){double v=d1/(d1-d3);accept(p,a.add(ab.mul(v)),id,1-v,v,0,h);return;}
        Point cp=p.sub(c);double d5=ab.dot(cp),d6=ac.dot(cp);
        if(d6>=0&&d5<=d6){accept(p,c,id,0,0,1,h);return;}
        double vb=d5*d2-d1*d6;
        if(vb<=0&&d2>=0&&d6<=0){double w=d2/(d2-d6);accept(p,a.add(ac.mul(w)),id,1-w,0,w,h);return;}
        double va=d3*d6-d5*d4;
        if(va<=0&&d4-d3>=0&&d5-d6>=0){double w=(d4-d3)/((d4-d3)+(d5-d6));accept(p,b.add(c.sub(b).mul(w)),id,0,1-w,w,h);return;}
        double sum=va+vb+vc;if(Math.abs(sum)<1e-20)return;double v=vb/sum,w=vc/sum;
        accept(p,a.add(ab.mul(v)).add(ac.mul(w)),id,1-v-w,v,w,h);
    }
    private static void accept(Point p,Point q,int id,double u,double v,double w,Hit h){double d=p.sub(q).dot(p.sub(q));if(d<h.distance){h.distance=d;h.face=id;h.u=u;h.v=v;h.w=w;}}
    private static double axis(Point p,int i){return i==0?p.x():i==1?p.y():p.z();}
}
