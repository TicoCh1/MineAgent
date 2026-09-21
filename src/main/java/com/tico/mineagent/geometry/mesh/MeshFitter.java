package com.tico.mineagent.geometry.mesh;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/** MoreScript voxel_lib scoring adapted to bounded Java sampling (2026-09-05).
 * Copyright (c) 2026 Tang; GPL-3.0-or-later. Scores are 3*overlap - 2*candidateVolume.
 * Intentional differences: actual Minecraft outline-shape masks, explicit resolution,
 * deterministic ties, no orientation heuristics, no native/parallel world access.
 */
public final class MeshFitter {
    public static final long MAX_SAMPLES=8_388_608;
    public record Candidate(String key,BitSet occupied) {
        public Candidate { occupied=(BitSet)occupied.clone(); }
    }
    public record Cell(int x,int y,int z,int candidate,double fill,int rgb) {}
    public record Result(List<Cell> cells,long visited,long samples) {}
    /** Coarse mode samples the same MoreScript-derived mesh at block centers.
     * It skips sub-block masks/scoring, so ordinary volumes do not pay the refinement cost. */
    public static Result voxelize(MeshData mesh,int minX,int minY,int minZ,int maxX,int maxY,int maxZ,
                                  double shell,boolean colors) {
        long cells=Math.multiplyExact(Math.multiplyExact((long)maxX-minX+1,(long)maxY-minY+1),(long)maxZ-minZ+1);
        if(minX>maxX||minY>maxY||minZ>maxZ||cells>com.tico.mineagent.geometry.EditRegionLimiter.MAX_TRAVERSAL_BLOCKS)
            throw new IllegalArgumentException("Coarse mesh exceeds the traversal budget or has inverted bounds.");
        if(!Double.isFinite(shell)||shell<0)throw new IllegalArgumentException("hollow_thickness must be finite and nonnegative.");
        mesh.requireClosed();
        MeshVolume volume=new MeshVolume(mesh);List<Cell> result=new ArrayList<>();long start=System.nanoTime();
        for(int y=minY;y<=maxY;y++)for(int z=minZ;z<=maxZ;z++)for(int x=minX;x<=maxX;x++) {
            if(Thread.currentThread().isInterrupted()||System.nanoTime()-start>8_000_000_000L)
                throw new IllegalArgumentException("Mesh generation exceeded its time budget; no mesh blocks were applied. Split the mesh.");
            if(volume.contains(x+.5,y+.5,z+.5,shell))
                result.add(new Cell(x,y,z,0,1,colors?volume.color(x+.5,y+.5,z+.5):-1));
        }
        return new Result(List.copyOf(result),cells,cells);
    }
    public static int choose(BitSet target,List<Candidate> candidates) {
        int best=-1,bestScore=0,bestInside=-1;
        for(int i=0;i<candidates.size();i++) {
            Candidate c=candidates.get(i);BitSet overlap=(BitSet)c.occupied.clone();overlap.and(target);
            int inside=overlap.cardinality(),score=3*inside-2*c.occupied.cardinality();
            if(score>bestScore||(score==bestScore&&score>0&&inside>bestInside)) {best=i;bestScore=score;bestInside=inside;}
        }
        return best;
    }
    public static Result fit(MeshData mesh,int minX,int minY,int minZ,int maxX,int maxY,int maxZ,
                             int resolution,double shell,List<Candidate> candidates,boolean colors) {
        if(resolution!=8&&resolution!=16&&resolution!=32)throw new IllegalArgumentException("resolution must be 8, 16 or 32.");
        long cells=Math.multiplyExact(Math.multiplyExact((long)maxX-minX+1,(long)maxY-minY+1),(long)maxZ-minZ+1);
        long samples=Math.multiplyExact(cells,(long)resolution*resolution*resolution);
        if(cells<0||samples>MAX_SAMPLES)throw new IllegalArgumentException("Mesh fit exceeds "+MAX_SAMPLES+" samples after clipping. Reduce dimensions/resolution or split the mesh.");
        if(candidates.isEmpty())throw new IllegalArgumentException("No eligible shape candidates.");
        if(!Double.isFinite(shell)||shell<0)throw new IllegalArgumentException("hollow_thickness must be finite and nonnegative.");
        mesh.requireClosed();
        MeshVolume volume=new MeshVolume(mesh);List<Cell> result=new ArrayList<>();int n=resolution*resolution*resolution;
        long start=System.nanoTime();
        for(int y=minY;y<=maxY;y++)for(int z=minZ;z<=maxZ;z++)for(int x=minX;x<=maxX;x++) {
            if(Thread.currentThread().isInterrupted()||System.nanoTime()-start>8_000_000_000L)
                throw new IllegalArgumentException("Mesh fitting exceeded its time budget; no mesh blocks were applied. Reduce dimensions/resolution or split the mesh.");
            BitSet target=new BitSet(n);int index=0;
            for(int i=0;i<resolution;i++)for(int j=0;j<resolution;j++)for(int k=0;k<resolution;k++,index++)
                if(volume.contains(x+(i+.5)/resolution,y+(j+.5)/resolution,z+(k+.5)/resolution,shell))target.set(index);
            if(target.isEmpty())continue;
            int picked=choose(target,candidates);
            if(picked>=0)result.add(new Cell(x,y,z,picked,target.cardinality()/(double)n,colors?volume.color(x+.5,y+.5,z+.5):-1));
        }
        return new Result(List.copyOf(result),cells,samples);
    }
    private MeshFitter() {}
}
