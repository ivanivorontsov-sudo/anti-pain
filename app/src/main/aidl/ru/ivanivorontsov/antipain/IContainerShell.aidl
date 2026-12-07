package ru.ivanivorontsov.antipain;

interface IContainerShell {
    void destroy() = 16777114;
    String createProfile(int parentUserId, int number) = 1;
    String installExisting(String packageName, int userId) = 2;
    String removeFromProfile(String packageName, int userId) = 3;
    String removeProfile(int userId) = 4;
    String listProfiles() = 5;
}
