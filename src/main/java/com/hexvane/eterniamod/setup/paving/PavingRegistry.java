package com.hexvane.eterniamod.setup.paving;

import com.google.gson.*;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.housing.relocation.SnapshotFiles;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Write-ahead native edit journal. Pending regions remain protected after any interrupted write. */
final class PavingRegistry {
    enum State { PENDING, COMPLETE, RESTORED }
    record Operation(UUID id,UUID actor,String world,PlotRect rect,int y,SnapshotFiles.Saved before,SnapshotFiles.Saved after,State state) {
        Operation {
            Objects.requireNonNull(id);Objects.requireNonNull(actor);Objects.requireNonNull(before);Objects.requireNonNull(after);Objects.requireNonNull(state);
            if(world==null||world.isBlank()||world.length()>128)throw new IllegalArgumentException("Invalid paving world");
            requireGeometry(rect,y);
        }
        Operation state(State value){return new Operation(id,actor,world,rect,y,before,after,value);}
    }
    record FileData(int version,Map<UUID,Operation> operations){}
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().create();
    private final Path file;private Map<UUID,Operation> operations=Map.of();private byte[] last;
    private volatile Map<String,List<Operation>> pendingRoads=Map.of();
    PavingRegistry(Path directory)throws IOException {
        Files.createDirectories(directory);file=directory.resolve("operations.json");
        if(Files.exists(file)) {
            if(Files.isSymbolicLink(file)||Files.size(file)>16_777_216)throw new IOException("Unsafe paving journal");
            last=Files.readAllBytes(file);
            try{var data=JSON.fromJson(new String(last,StandardCharsets.UTF_8),FileData.class);if(data==null||data.version!=1||data.operations==null)throw new IllegalArgumentException("Invalid paving journal");
                data.operations.forEach((id,op)->{if(op==null||!id.equals(op.id))throw new IllegalArgumentException("Paving journal identity differs");});operations=Map.copyOf(data.operations);
                pendingRoads=pendingIn(operations);
            }catch(RuntimeException e){throw new IOException("Paving journal could not load",e);}
        }
    }
    private static Map<String,List<Operation>> pendingIn(Map<UUID,Operation> entries) {
        var byWorld = new HashMap<String,List<Operation>>();
        for (var operation : entries.values()) {
            if (operation.state() == State.PENDING)
                byWorld.computeIfAbsent(operation.world(), ignored -> new ArrayList<>()).add(operation);
        }
        byWorld.replaceAll((world, roads) -> List.copyOf(roads));
        return Map.copyOf(byWorld);
    }
    List<PlotRect> protectedRects(String world) {
        return pendingRoads.getOrDefault(world,List.of()).stream().map(Operation::rect).toList();
    }
    boolean protectedColumn(String world,int x,int z,UUID writing) {
        var roads=pendingRoads.getOrDefault(world,List.of());
        for(int i=0;i<roads.size();i++) {
            var op=roads.get(i);
            if(!op.id().equals(writing) && op.rect().contains(x,z))return true;
        }
        return false;
    }
    synchronized List<Operation> all(){return List.copyOf(operations.values());}
    synchronized Operation get(UUID id){return operations.get(id);}
    synchronized void put(Operation op)throws IOException {
        if(last==null?Files.exists(file):!Files.exists(file)||!MessageDigest.isEqual(last,Files.readAllBytes(file)))throw new IOException("Paving journal changed outside this server");
        var previous=operations.get(op.id);if(previous!=null){
            if(!previous.state(op.state).equals(op))throw new IOException("Paving operation identity changed");
            if(previous.state==State.RESTORED&&op.state!=State.RESTORED||previous.state==State.COMPLETE&&op.state==State.RESTORED)throw new IOException("Invalid paving journal transition");
        }else if(op.state!=State.PENDING)throw new IOException("New paving must start pending before a world write");
        var next=new TreeMap<UUID,Operation>(operations);next.put(op.id,op);
        byte[] bytes=JSON.toJson(new FileData(1,next)).getBytes(StandardCharsets.UTF_8);
        Path pending=file.resolveSibling("operations.pending-"+UUID.randomUUID());
        var previousRoads=pendingRoads;
        var nextRoads=pendingIn(next);
        // Protect new work while it is being recorded. Retain old protection until the replacement is durable.
        if(op.state()==State.PENDING)pendingRoads=nextRoads;
        try {
            try(var channel=FileChannel.open(pending,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){
                var buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())channel.write(buffer);channel.force(true);
            }
            Files.move(pending,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } catch(IOException | RuntimeException failure) {
            pendingRoads=previousRoads;
            throw failure;
        } finally {
            Files.deleteIfExists(pending);
        }
        pendingRoads=nextRoads;
        operations=Map.copyOf(next);last=bytes;
    }
    /** Admin forget: writes the journal again without one world's operations. Refuses while any of them is pending. */
    synchronized int removeWorld(String world)throws IOException {
        if(operations.values().stream().anyMatch(op->op.world().equals(world)&&op.state()==State.PENDING))throw new IOException("Paving in this world is still being written");
        var next=new TreeMap<UUID,Operation>(operations);
        if(!next.values().removeIf(op->op.world().equals(world)))return 0;
        if(last==null?Files.exists(file):!Files.exists(file)||!MessageDigest.isEqual(last,Files.readAllBytes(file)))throw new IOException("Paving journal changed outside this server");
        byte[] bytes=JSON.toJson(new FileData(1,next)).getBytes(StandardCharsets.UTF_8);
        Path pending=file.resolveSibling("operations.pending-"+UUID.randomUUID());
        try {
            try(var channel=FileChannel.open(pending,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){
                var buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())channel.write(buffer);channel.force(true);
            }
            Files.move(pending,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending);
        }
        int removed=operations.size()-next.size();
        pendingRoads=pendingIn(next);operations=Map.copyOf(next);last=bytes;
        return removed;
    }
    static PlotRect rectangle(int x,int z,int endX,int endZ,int y){
        long width=Math.abs((long)x-endX)+1,depth=Math.abs((long)z-endZ)+1;
        if(width>128||depth>128||width*depth>512)throw new IllegalArgumentException("Pave at most 512 ground blocks per segment, with each side at most 128 blocks");
        var result=new PlotRect(Math.min(x,endX),Math.min(z,endZ),(int)width,(int)depth);requireGeometry(result,y);return result;
    }
    static void requireGeometry(PlotRect rect,int y){if(rect==null||rect.width()>128||rect.depth()>128||rect.area()>512||y<0||y>316)throw new IllegalArgumentException("Paving requires a small level ground rectangle within supported world height");}
    static void requireBounds(PlotRect rect,int y,List<Integer> bounds){if(!bounds.equals(List.of(rect.x(),y,rect.z(),rect.endX(),y+1,rect.endZ())))throw new IllegalArgumentException("Paving snapshot bounds differ from its journal footprint");}
    static void requireClear(PlotRect candidate,Collection<PlotRect> forbidden){if(forbidden.stream().anyMatch(candidate::overlaps))throw new IllegalStateException("The road overlaps a plot, reserved claim, or protected road/portal. Choose unclaimed ground beside it.");}
}
