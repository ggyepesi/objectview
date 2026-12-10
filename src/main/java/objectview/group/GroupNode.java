package objectview.group;

public record GroupNode(ViewableGroup<?> group) {
    public String getName() {
        return group.getDisplayName();
    }

    public String getFullName() {
        return group.getFullName();
    }

    @Override
    public String toString() {
        // Inferred children are subsets of the group's members and add no new members.
        int count = StrictMemberHierarchy.distinctMemberCount(group.branchMembers());
        return group.getDisplayName() + " (" + count + ")";
    }
}
