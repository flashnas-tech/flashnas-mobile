package com.hea.cli
import com.hea.cli.mobile.backup.androidBackupDirectory
import kotlin.test.*
class AndroidBackupDirectoryTest {
 @Test fun sourceHierarchyOmitsStorageRootAndVolume() {
  assertEquals(listOf("DCIM","Camera","旅行 空格"),androidBackupDirectory("external_primary","DCIM/Camera/旅行 空格/"))
  assertEquals(androidBackupDirectory("external_primary","DCIM/Camera/"),androidBackupDirectory("ABCD-1234","DCIM/Camera/"))
  assertNotEquals(androidBackupDirectory("external_primary","DCIM/Camera/"),androidBackupDirectory("external_primary","Pictures/Camera/"))
  assertEquals(emptyList(),androidBackupDirectory("external_primary",""))
  assertEquals(listOf("DCIM","Camera"),androidBackupDirectory("external","DCIM/Camera"))
 }
 @Test fun untrustedPathsAreNotFlattenedOrSanitizedIntoCollisions() {
  for(path in listOf("/DCIM","../Camera","DCIM/../Camera","DCIM//Camera","DCIM/./Camera","DCIM/\\Camera","DCIM/\u0000"))
   assertFailsWith<IllegalArgumentException> {androidBackupDirectory("external_primary",path)}
  for(volume in listOf("", "../a", "a/b", "a b")) assertFailsWith<IllegalArgumentException>{androidBackupDirectory(volume,"DCIM")}
 }
}
