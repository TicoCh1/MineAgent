package com.tico.mineagent.palette;

/** Shared perceptual color metric adapted from MoreScript OklabColor.
 * Copyright (c) 2026 Tang; GPL-3.0-or-later. Modified for shared server-safe use. */
public record Oklab(double l,double a,double b) {
        public static Oklab of(int rgb) {
            double r=linear(((rgb>>16)&255)/255.0),g=linear(((rgb>>8)&255)/255.0),b=linear((rgb&255)/255.0);
            double l=Math.cbrt(.4122214708*r+.5363325363*g+.0514459929*b),m=Math.cbrt(.2119034982*r+.6806995451*g+.1073969566*b),s=Math.cbrt(.0883024619*r+.2817188376*g+.6299787005*b);
            return new Oklab(.2104542553*l+.793617785*m-.0040720468*s,1.9779984951*l-2.428592205*m+.4505937099*s,.0259040371*l+.7827717662*m-.808675766*s);
        }
        private static double linear(double c){return c<=.04045?c/12.92:Math.pow((c+.055)/1.055,2.4);}
        public double distance(Oklab other){return Math.sqrt(Math.pow(l-other.l,2)+Math.pow(a-other.a,2)+Math.pow(b-other.b,2));}
    }
