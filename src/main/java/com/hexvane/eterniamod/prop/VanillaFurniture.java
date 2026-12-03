package com.hexvane.eterniamod.prop;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Placeable vanilla furniture organized by its source set. Entries are shared by all plots. */
public final class VanillaFurniture {
    public record Piece(String set,String block) {
        public String id(){return block.replaceFirst("^Furniture_","").toLowerCase(Locale.ROOT);}
        public String prefab(){return "EterniaMod/Props/"+block+".prefab.json";}
    }
    private static final Map<String,Piece> pieces=new LinkedHashMap<>();
    private static final Map<String,List<Piece>> sets=new TreeMap<>();
    static {
        try(var reader=new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                VanillaFurniture.class.getResourceAsStream("/Server/EterniaMod/Furniture.tsv")),StandardCharsets.UTF_8))) {
            for(String line:reader.lines().toList()){
                String[] parts=line.split("\t");
                var piece=new Piece(parts[0],parts[1]);
                if(pieces.putIfAbsent(piece.id(),piece)!=null) throw new IllegalArgumentException("Duplicate furniture: "+piece.id());
                sets.computeIfAbsent(piece.set(),key->new ArrayList<>()).add(piece);
            }
            sets.replaceAll((key,value)->List.copyOf(value));
        } catch(IOException e){throw new UncheckedIOException(e);}
    }
    private VanillaFurniture(){}
    public static boolean includes(String id){return pieces.containsKey(id);}
    public static Map<String,List<Piece>> sets(){return Collections.unmodifiableMap(sets);}
}
