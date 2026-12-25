plugins {
    id("maven-publish")
    id("net.fabricmc.fabric-loom") version "1.19-SNAPSHOT" apply false
    id("net.fabricmc.fabric-loom-remap") version "1.19-SNAPSHOT" apply false

    // https://github.com/ReplayMod/preprocessor
    // https://github.com/Fallen-Breath/preprocessor
    // https://jitpack.io/#Fallen-Breath/preprocessor
    id("com.replaymod.preprocess") version "c5abb4fb12"
    id("org.glavo.gradle-wrapper-neo") version "0.2.0"
}

preprocess {
    strictExtraMappings.set(false)

    val mc11802     = createNode("1.18.2",  1_18_02, "mojang")
    val mc11904     = createNode("1.19.4",  1_19_04, "mojang")
    val mc12001     = createNode("1.20.1",  1_20_01, "mojang")
    val mc12002     = createNode("1.20.2",  1_20_02, "mojang")
    val mc12004     = createNode("1.20.4",  1_20_04, "mojang")
    val mc12006     = createNode("1.20.6",  1_20_06, "mojang")
    val mc12101     = createNode("1.21.1",  1_21_01, "mojang")
    val mc12103     = createNode("1.21.3",  1_21_03, "mojang")
    val mc12104     = createNode("1.21.4",  1_21_04, "mojang")
    val mc12105     = createNode("1.21.5",  1_21_05, "mojang")
    val mc12108     = createNode("1.21.8",  1_21_08, "mojang")
    val mc12110     = createNode("1.21.10", 1_21_10, "mojang")
    val mc12111     = createNode("1.21.11", 1_21_11, "mojang")
    val mc260102    = createNode("26.1.2",  26_01_02,"mojang")
    val mc260200    = createNode("26.2",    26_02_00,"mojang")
    val mc260300    = createNode("26.3",    26_03_00,"mojang")
    val mc260400    = createNode("26.4",    26_04_00,"mojang")

    mc11802 .link(mc11904, file("versions/mapping-1.18.2-1.19.4.txt"))
    mc11904 .link(mc12001, null)
    mc12001 .link(mc12002, null)
    mc12002 .link(mc12004, null)
    mc12004 .link(mc12006, null)
    mc12006 .link(mc12101, null)
    mc12101 .link(mc12103, null)
    mc12103 .link(mc12104, null)
    mc12104 .link(mc12105, file("versions/mapping-1.21.4-1.21.5.txt"))
    mc12105 .link(mc12108, null)
    mc12108 .link(mc12110, null)
    mc12110 .link(mc12111, null)
    mc12111 .link(mc260102,file("versions/mapping-1.21.11-26.1.2.txt"))
    mc260102.link(mc260200,file("versions/mapping-26.1.2-26.2.txt"))
    mc260200.link(mc260300,file("versions/mapping-26.2-26.3.txt"))
    mc260300.link(mc260400,file("versions/mapping-26.3-26.4.txt"))

    // See https://github.com/Fallen-Breath/fabric-mod-template/blob/1d72d77a1c5ce0bf060c2501270298a12adab679/build.gradle#L55-L63
    for (node in getNodes()) {
        findProject(node.project)
            ?.ext
            ?.set("mcVersion", node.mcVersion)
    }
}
