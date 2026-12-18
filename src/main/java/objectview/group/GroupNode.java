package objectview.group;

public record GroupNode(ViewableGroup<?> group, boolean showCount, boolean countFirst) {
    public GroupNode(ViewableGroup<?> group) {
        this(group, true, false);
    }

    public String getName() {
        return group.getDisplayName();
    }

    public String getFullName() {
        return group.getFullName();
    }

    @Override public String toString() {
        if (!showCount) return getName();
        int count = StrictMemberHierarchy.distinctMemberCount(group.branchMembers());
        String amount = "(" + count + ")";
        return countFirst ? amount + " " + getName() : getName() + " " + amount;
    }
}
