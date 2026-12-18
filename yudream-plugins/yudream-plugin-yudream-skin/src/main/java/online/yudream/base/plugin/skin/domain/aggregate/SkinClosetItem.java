package online.yudream.base.plugin.skin.domain.aggregate;

/** type / model 是收进衣柜时的材质类型与手臂样式；旧条目为空，按材质库主记录处理。 */
public record SkinClosetItem(
        String id,
        String userId,
        String textureHash,
        String itemName,
        Long createdAt,
        String type,
        String model
) {
    public SkinClosetItem withItemName(String newItemName) {
        return new SkinClosetItem(id, userId, textureHash, newItemName, createdAt, type, model);
    }

    public SkinClosetItem withAppearance(String newType, String newModel) {
        return new SkinClosetItem(id, userId, textureHash, itemName, createdAt, newType, newModel);
    }
}
