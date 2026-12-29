package local.lolproject.replay;

interface CatalogDatabase {
    // Write callbacks serialize the digest lookup and publish step across importers.
    <T> T catalog(boolean write, MysqlQueue.Work<T> work);
}
