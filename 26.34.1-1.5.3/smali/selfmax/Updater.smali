.class public final Lselfmax/Updater;
.super Ljava/lang/Object;
.source "SelfMaxUpdater"


# static fields
# SelfMax release build number. The in-app updater compares this value with
# the number parsed from the latest GitHub release tag, which must look like
# "selfmax-<number>" (a plain "v<number>" tag is also accepted). To bump the
# version for a new release, change this one constant and tag the GitHub
# release "selfmax-<new number>" with the built APK attached as an asset.
.field public static final CURRENT_BUILD:I = 0x3

.field private static started:Z


# direct methods
.method public constructor <init>()V
    .locals 0

    invoke-direct {p0}, Ljava/lang/Object;-><init>()V

    return-void
.end method

.method public static check(Landroid/app/Activity;)V
    .locals 2

    :try_start_0
    sget-boolean v0, Lselfmax/Updater;->started:Z

    if-nez v0, :cond_done

    const/4 v0, 0x1

    sput-boolean v0, Lselfmax/Updater;->started:Z

    new-instance v0, Lselfmax/UpdaterNet;

    invoke-direct {v0, p0}, Lselfmax/UpdaterNet;-><init>(Landroid/app/Activity;)V

    new-instance v1, Ljava/lang/Thread;

    invoke-direct {v1, v0}, Ljava/lang/Thread;-><init>(Ljava/lang/Runnable;)V

    invoke-virtual {v1}, Ljava/lang/Thread;->start()V
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :cond_done

    :cond_done
    return-void
.end method

.method public static parseBuild(Ljava/lang/String;)I
    .locals 3

    const/4 v0, -0x1

    if-nez p0, :cond_parse

    return v0

    :cond_parse
    :try_start_0
    const-string v1, "selfmax-"

    invoke-virtual {p0, v1}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v2

    if-eqz v2, :cond_v

    const/16 v1, 0x8

    invoke-virtual {p0, v1}, Ljava/lang/String;->substring(I)Ljava/lang/String;

    move-result-object p0

    goto :cond_int

    :cond_v
    const-string v1, "v"

    invoke-virtual {p0, v1}, Ljava/lang/String;->startsWith(Ljava/lang/String;)Z

    move-result v2

    if-eqz v2, :cond_int

    const/4 v1, 0x1

    invoke-virtual {p0, v1}, Ljava/lang/String;->substring(I)Ljava/lang/String;

    move-result-object p0

    :cond_int
    invoke-static {p0}, Ljava/lang/Integer;->parseInt(Ljava/lang/String;)I

    move-result v0
    :try_end_0
    .catch Ljava/lang/Throwable; {:try_start_0 .. :try_end_0} :cond_ret

    :cond_ret
    return v0
.end method

.method public static extractJsonString(Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;
    .locals 6

    const/4 v0, 0x0

    invoke-virtual {p0, p1, p2}, Ljava/lang/String;->indexOf(Ljava/lang/String;I)I

    move-result v1

    if-gez v1, :cond_0

    return-object v0

    :cond_0
    const/16 v2, 0x3a

    invoke-virtual {p0, v2, v1}, Ljava/lang/String;->indexOf(II)I

    move-result v1

    if-gez v1, :cond_1

    return-object v0

    :cond_1
    const/16 v2, 0x22

    add-int/lit8 v3, v1, 0x1

    invoke-virtual {p0, v2, v3}, Ljava/lang/String;->indexOf(II)I

    move-result v3

    if-gez v3, :cond_2

    return-object v0

    :cond_2
    add-int/lit8 v4, v3, 0x1

    invoke-virtual {p0, v2, v4}, Ljava/lang/String;->indexOf(II)I

    move-result v5

    if-gez v5, :cond_3

    return-object v0

    :cond_3
    invoke-virtual {p0, v4, v5}, Ljava/lang/String;->substring(II)Ljava/lang/String;

    move-result-object p0

    return-object p0
.end method

.method public static findApkUrl(Ljava/lang/String;)Ljava/lang/String;
    .locals 5

    const/4 v0, 0x0

    const/4 v1, 0x0

    :goto_loop
    const-string v2, "\"browser_download_url\""

    invoke-static {p0, v2, v1}, Lselfmax/Updater;->extractJsonString(Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;

    move-result-object v3

    if-nez v3, :cond_ret_null

    const-string v2, ".apk"

    invoke-virtual {v3, v2}, Ljava/lang/String;->endsWith(Ljava/lang/String;)Z

    move-result v4

    if-eqz v4, :cond_found

    invoke-virtual {p0, v3, v1}, Ljava/lang/String;->indexOf(Ljava/lang/String;I)I

    move-result v1

    if-gez v1, :cond_ret_null

    invoke-virtual {v3}, Ljava/lang/String;->length()I

    move-result v4

    add-int/2addr v1, v4

    goto :goto_loop

    :cond_found
    return-object v3

    :cond_ret_null
    return-object v0
.end method
