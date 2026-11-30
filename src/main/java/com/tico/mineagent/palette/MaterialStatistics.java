package com.tico.mineagent.palette;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Weighted population variance of all surface texels, not variance of palette clusters. */
public final class MaterialStatistics {
    private MaterialStatistics() {}
    public record Texel(double r,double g,double b,double weight) {}
    public static double[] variance(List<Texel> texels,PaletteColorSpace space) {
        double total=0;double[] mean=new double[3],m2=new double[3];List<double[]> hues=new ArrayList<>();
        for(Texel t:texels){
            if(!Double.isFinite(t.weight)||t.weight<0)throw new IllegalArgumentException("Invalid texel weight");
            double[] rgb={t.r,t.g,t.b};PaletteColorSpace.triple(rgb);
            for(double v:rgb)if(v<0||v>1)throw new IllegalArgumentException("Texel RGB must be in [0,1]");
            if(t.weight==0)continue;
            double[] c=space.coordinates(rgb);total+=t.weight;
            if(!Double.isFinite(total))throw new IllegalArgumentException("Weight sum overflow");
            if(space.hue()&&c[1]>1e-12)hues.add(new double[]{c[0],t.weight});
            if(space==PaletteColorSpace.HSL_BICONE)c[1]*=1-Math.abs(2*c[2]-1);
            for(int i=0;i<3;i++){double d=c[i]-mean[i];mean[i]+=d*t.weight/total;m2[i]+=t.weight*d*(c[i]-mean[i]);}
        }
        if(total==0)return new double[3];
        for(int i=0;i<3;i++)m2[i]=Math.max(0,m2[i]/total);
        if(space.hue())m2[0]=hueVariance(hues);
        return m2;
    }
    /** Intrinsic circular variance: minimum E(shortestArc(h, mean)^2), turns squared.
     * Sweep unwrap cuts, constrain each mean to its valid half-circle interval.
     * Achromatic texels are excluded by the caller, never assigned red hue.
     */
    public static double hueVariance(List<double[]> samples) {
        if(samples.isEmpty())return 0;
        List<double[]> p=new ArrayList<>();double weight=0;
        for(double[] s:samples){
            if(s.length!=2||!Double.isFinite(s[0])||!Double.isFinite(s[1])||s[1]<0)throw new IllegalArgumentException("Invalid hue sample");
            if(s[1]>0){p.add(new double[]{s[0]-Math.floor(s[0]),s[1]});weight+=s[1];}
        }
        if(p.isEmpty())return 0;
        if(!Double.isFinite(weight))throw new IllegalArgumentException("Weight sum overflow");
        p.sort(Comparator.comparingDouble(a->a[0]));double sum=0,square=0;
        for(double[] s:p){s[1]/=weight;sum+=s[0]*s[1];square+=s[0]*s[0]*s[1];}
        double best=Double.POSITIVE_INFINITY;
        for(int k=0;k<p.size();k++){
            double min=p.get(k)[0],max=k==0?p.getLast()[0]:p.get(k-1)[0]+1;
            double lo=max-.5,hi=min+.5;
            if(lo<=hi+1e-12){double center=Math.max(lo,Math.min(hi,sum));best=Math.min(best,square-2*center*sum+center*center);}
            double[] s=p.get(k);sum+=s[1];square+=(2*s[0]+1)*s[1];
        }
        return Math.max(0,best);
    }
}
