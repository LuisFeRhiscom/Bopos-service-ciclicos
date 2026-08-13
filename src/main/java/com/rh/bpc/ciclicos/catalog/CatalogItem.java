package com.rh.bpc.ciclicos.catalog;

/**
 * Articulo del catalogo, en la forma minima que necesita la APK para validar un escaneo.
 *
 * @param itemId codigo interno con el que BoposSuite identifica las lineas del conteo
 * @param barCode EAN impreso en el envase, que es lo que lee el operario
 * @param name nombre del producto
 * @param unitOfMeasure unidad de medida, ya sin el prefijo del catalogo
 */
public record CatalogItem(String itemId, String barCode, String name, String unitOfMeasure) {

    public CatalogItem {
        itemId = itemId == null ? "" : itemId.trim();
        barCode = barCode == null ? "" : barCode.trim();
        name = name == null ? "" : name.trim();
        unitOfMeasure = unitOfMeasure == null ? "" : unitOfMeasure.trim();
    }

    public boolean usable() {
        return !itemId.isBlank();
    }
}
