package com.hexvane.eterniamod.prop;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Placeable vanilla furniture organized by its source set. Entries are shared by all plots. */
public final class VanillaFurniture {
    public record Piece(String set,String block,String id,String prefab,String name) {
        Piece(String set,String block) {
            this(set,block,block.replaceFirst("^Furniture_","").toLowerCase(Locale.ROOT),
                "EterniaMod/Props/"+block+".prefab.json",null);
        }
        public String collectionImage() {
            return set.equals("Trees") ? "eternia:prop/" + id : block;
        }
        public String displayName() {
            return name!=null?name:com.hexvane.eterniamod.ui.UiPresentation.itemName(block);
        }
    }
    private static final Map<String,Piece> pieces=new LinkedHashMap<>();
    private static final Map<String,List<Piece>> sets=new TreeMap<>();
    static {
        try(var reader=new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                VanillaFurniture.class.getResourceAsStream("/Server/EterniaMod/Furniture.tsv")),StandardCharsets.UTF_8))) {
            for(String line:reader.lines().toList()){
                String[] parts=line.split("\t");
                var piece=new Piece(parts[0],parts[1]);
                register(piece);
            }
            try(var trees=new BufferedReader(new InputStreamReader(Objects.requireNonNull(
                VanillaFurniture.class.getResourceAsStream("/Server/EterniaMod/YardTrees.tsv")),StandardCharsets.UTF_8))) {
                for(String line:trees.lines().toList()) {
                    var fields=line.split("\t");
                    register(new Piece("Trees",fields[2],fields[0],fields[3],fields[1]));
                }
            }
            sets.replaceAll((key,value)->List.copyOf(value));
        } catch(IOException e){throw new UncheckedIOException(e);}
    }
    private static void register(Piece piece) {
        if(pieces.putIfAbsent(piece.id(),piece)!=null) throw new IllegalArgumentException("Duplicate decoration: "+piece.id());
        sets.computeIfAbsent(piece.set(),key->new ArrayList<>()).add(piece);
    }
    public static String setCount(String set,int count) { return count+(set.equals("Trees")?" trees":" pieces"); }
    private VanillaFurniture(){}
    public static boolean includes(String id){return pieces.containsKey(id);}
    public static Map<String,List<Piece>> sets(){return Collections.unmodifiableMap(sets);}
}
