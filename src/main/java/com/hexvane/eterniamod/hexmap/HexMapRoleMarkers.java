package com.hexvane.eterniamod.hexmap;

import com.hexvane.eterniamod.hexplots.HexCoord;
import com.hexvane.eterniamod.hexplots.HexLattice;
import com.hexvane.eterniamod.housing.PlotRect;
import com.hexvane.eterniamod.production.PlotRoles.Role;
import java.util.Map;

/** Tile-clipped pixel icons. World coordinates keep icons aligned across chunk seams. */
final class HexMapRoleMarkers {
    private static final String[] HOUSE = {"...#...", "..###..", ".##.##.", "#######", ".##.##.", ".##.##.", ".##.##."};
    private static final String[] PICK = {"..###..", "....##.", "....###", "...#..#", "..#...#", ".#.....", "#......"};

    static void draw(int[] pixels, int width, int height, int cx, int cz, HexLattice lattice, Map<HexCoord, Role> roles) {
        int tile = HexMapPixels.TILE_BLOCKS;
        for (var cell : lattice.cellsTouching(new PlotRect(cx * tile, cz * tile, tile, tile))) {
            Role role = roles.get(cell);
            if (role == null) continue;
            String[] shape = role == Role.HOUSE ? HOUSE : PICK;
            double unit = Math.min(1.6, Math.min(lattice.cellWidth(), lattice.cellDepth()) / 14.0);
            double x0 = lattice.centerX(cell) - 3.5 * unit;
            double z0 = lattice.centerZ(cell) + lattice.cellDepth() * .26 - 3.5 * unit;
            double dx = (double) tile / width, dz = (double) tile / height;
            for (int y = Math.max(0, (int)Math.floor((z0-unit-cz*tile)/dz)); y < height; y++) {
                int row = (int)Math.floor((cz*tile + (y+.5)*dz-z0)/unit);
                if (row > 7) break;
                for (int x = Math.max(0, (int)Math.floor((x0-unit-cx*tile)/dx)); x < width; x++) {
                    int col = (int)Math.floor((cx*tile + (x+.5)*dx-x0)/unit);
                    if (col > 7) break;
                    if (ink(shape,row,col)) pixels[y*width+x] = role == Role.HOUSE ? 0xFFF3DAFF : 0xFFD27AFF;
                    else if (ink(shape,row-1,col) || ink(shape,row+1,col) || ink(shape,row,col-1) || ink(shape,row,col+1))
                        pixels[y*width+x] = 0x172326FF;
                }
            }
        }
    }

    private static boolean ink(String[] shape, int row, int col) {
        return row >= 0 && row < shape.length && col >= 0 && col < shape[row].length() && shape[row].charAt(col) == '#';
    }
}
