package com.tico.mineagent.palette;

import java.util.Arrays;
import java.util.Locale;

/** Server-safe colour transforms. RGB is encoded sRGB in [0,1]; hue is in turns.
 * XYZ and CIELAB retain D65 (no implicit CSS Lab D50 adaptation).
 * Display-space distances match the material explorer, including cylindrical hue.
 */
public enum PaletteColorSpace {
    OKLAB("oklab"), SRGB("srgb"), LINEAR("linear"), HSV("hsv"), HSL("hsl"),
    HSL_BICONE("hsl-bicone"), XYZ("xyz"), LAB("lab");

    public final String id;
    private static final double[] WHITE = {.9504559270516716, 1, 1.0890577507598784};
    PaletteColorSpace(String id) { this.id = id; }
    public static PaletteColorSpace parse(String name) {
        for (var s : values()) if (s.id.equals(name.toLowerCase(Locale.ROOT))) return s;
        throw new IllegalArgumentException("Unknown color_space: " + name);
    }
    public static double[] rgb(String hex) {
        if (hex == null || !hex.matches("#[0-9a-fA-F]{6}")) throw new IllegalArgumentException("Expected #rrggbb");
        int n = Integer.parseInt(hex.substring(1), 16);
        return new double[]{((n >> 16) & 255)/255.0, ((n >> 8) & 255)/255.0, (n & 255)/255.0};
    }
    static double linear(double v) { return v <= .04045 ? v/12.92 : Math.pow((v+.055)/1.055, 2.4); }
    static double encode(double v) { return v <= .0031308 ? v*12.92 : 1.055*Math.pow(v,1/2.4)-.055; }
    public boolean hue() { return this == HSV || this == HSL || this == HSL_BICONE; }
    public double[] coordinates(double[] rgb) {
        triple(rgb);
        double r=rgb[0], g=rgb[1], b=rgb[2];
        if (this == SRGB) return rgb.clone();
        if (hue()) {
            double max=Math.max(r,Math.max(g,b)), min=Math.min(r,Math.min(g,b)), d=max-min, h=0;
            if(d>0) h=(max==r?(g-b)/d+(g<b?6:0):max==g?(b-r)/d+2:(r-g)/d+4)/6;
            double l=(max+min)/2;
            return this==HSV ? new double[]{h,max==0?0:d/max,max} : new double[]{h,d==0?0:d/(1-Math.abs(2*l-1)),l};
        }
        r=linear(r);g=linear(g);b=linear(b);
        if(this==LINEAR) return new double[]{r,g,b};
        if(this==OKLAB) {
            double l=Math.cbrt(.4122214708*r+.5363325363*g+.0514459929*b),
                m=Math.cbrt(.2119034982*r+.6806995451*g+.1073969566*b),
                s=Math.cbrt(.0883024619*r+.2817188376*g+.6299787005*b);
            return new double[]{.2104542553*l+.793617785*m-.0040720468*s,1.9779984951*l-2.428592205*m+.4505937099*s,.0259040371*l+.7827717662*m-.808675766*s};
        }
        double[] xyz={.4123907992659595*r+.35758433938387796*g+.1804807884018343*b,
            .21263900587151036*r+.7151686787677559*g+.07219231536073371*b,
            .01933081871559185*r+.11919477979462599*g+.9505321522496607*b};
        if(this==XYZ) return xyz;
        for(int i=0;i<3;i++){double t=xyz[i]/WHITE[i];xyz[i]=t>216.0/24389?Math.cbrt(t):(24389.0/27*t+16)/116;}
        return new double[]{116*xyz[1]-16,500*(xyz[0]-xyz[1]),200*(xyz[1]-xyz[2])};
    }
    public double[] varianceScales() {
        return switch(this) {
            case OKLAB -> new double[]{.12,.02,.02};
            case HSV,HSL,HSL_BICONE -> new double[]{1.0/12,.25,.25};
            case XYZ -> new double[]{WHITE[0]*WHITE[0]/4,.25,WHITE[2]*WHITE[2]/4};
            case LAB -> new double[]{2500,10000,10000};
            default -> new double[]{.25,.25,.25};
        };
    }
    public double[] project(double[] c, boolean variance) {
        triple(c);
        if(variance){
            int[] order=this==OKLAB||this==LAB?new int[]{1,0,2}:hue()?new int[]{0,2,1}:new int[]{0,1,2};
            double[] scales=varianceScales(), p=new double[3];
            for(int i=0;i<3;i++){if(c[i]<0)throw new IllegalArgumentException("Variance must be nonnegative");p[i]=c[order[i]]/scales[order[i]]*2.6-1.3;}
            return p;
        }
        if(this==OKLAB)return new double[]{c[1]*2.6,(c[0]-.5)*2.6,c[2]*2.6};
        if(this==LAB)return new double[]{c[1]/100*1.3,(c[0]/100-.5)*2.6,c[2]/100*1.3};
        if(hue()) {double radius=c[1]*1.3*(this==HSL_BICONE?1-Math.abs(2*c[2]-1):1);return new double[]{Math.cos(c[0]*Math.PI*2)*radius,(c[2]-.5)*2.6,Math.sin(c[0]*Math.PI*2)*radius};}
        double[] p=new double[3];for(int i=0;i<3;i++)p[i]=((this==XYZ?c[i]/WHITE[i]:c[i])-.5)*2.6;return p;
    }
    /** Inverse display coordinates; null means outside sRGB. */
    public double[] unproject(double[] p) {
        triple(p);double x=p[0],y=p[1],z=p[2];double[] rgb;
        if(this==OKLAB){
            double L=y/2.6+.5,a=x/2.6,b=z/2.6;
            double l=Math.pow(L+.3963377774*a+.2158037573*b,3),m=Math.pow(L-.1055613458*a-.0638541728*b,3),s=Math.pow(L-.0894841775*a-1.291485548*b,3);
            rgb=new double[]{encode(4.0767416621*l-3.3077115913*m+.2309699292*s),encode(-1.2684380046*l+2.6097574011*m-.3413193965*s),encode(-.0041960863*l-.7034186147*m+1.707614701*s)};
        } else if(this==LAB){
            double f=((y/2.6+.5)*100+16)/116;
            double[] v={f+x/1.3/5,f,f-z/1.3/2};
            for(int i=0;i<3;i++)v[i]=(v[i]>6.0/29?Math.pow(v[i],3):3*Math.pow(6.0/29,2)*(v[i]-4.0/29))*WHITE[i];
            rgb=fromXYZ(v);
        } else if(hue()) {
            double height=y/2.6+.5,radius=Math.hypot(x,z)/1.3,max=this==HSL_BICONE?1-Math.abs(2*height-1):1;
            if(height<0||height>1||radius>max+1e-8)return null;
            double h=(Math.atan2(z,x)/Math.PI/2+1)%1,s=max>1e-9?radius/max:0;
            rgb=new double[3];int[] ns=this==HSV?new int[]{5,3,1}:new int[]{0,8,4};
            for(int i=0;i<3;i++){
                double k=(ns[i]+h*(this==HSV?6:12))%(this==HSV?6:12);
                rgb[i]=this==HSV?height-height*s*Math.max(0,Math.min(Math.min(k,4-k),1)):height-s*Math.min(height,1-height)*Math.max(-1,Math.min(Math.min(k-3,9-k),1));
            }
        } else {
            rgb=new double[]{x/2.6+.5,y/2.6+.5,z/2.6+.5};
            if(this==XYZ){for(int i=0;i<3;i++)rgb[i]*=WHITE[i];rgb=fromXYZ(rgb);}
            else if(this==LINEAR)for(int i=0;i<3;i++)rgb[i]=encode(rgb[i]);
        }
        for(double c:rgb)if(!Double.isFinite(c)||c<-.000002||c>1.000002)return null;
        return Arrays.stream(rgb).map(c->Math.max(0,Math.min(1,c))).toArray();
    }
    private static double[] fromXYZ(double[] c){double x=c[0],y=c[1],z=c[2];return new double[]{encode(3.2409699419045226*x-1.537383177570094*y-.4986107602930034*z),encode(-.9692436362808796*x+1.8759675015077202*y+.04155505740717559*z),encode(.05563007969699366*x-.20397695888897652*y+1.0569715142428786*z)};}
    public static void triple(double[] c){if(c==null||c.length!=3||Arrays.stream(c).anyMatch(v->!Double.isFinite(v)))throw new IllegalArgumentException("Expected three finite numbers");}
    public static double distanceSquared(double[] a,double[] b){double sum=0;for(int i=0;i<3;i++)sum+=(a[i]-b[i])*(a[i]-b[i]);return sum;}
}
