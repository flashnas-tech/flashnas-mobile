import Foundation

/// IOS-FN-08. Compile with ProductPersonalFolder.swift for a standalone run.
@main
struct PersonalFolderTests {
    static func main() {
        var choice = ProductPersonalFolder(name: "Owner")
        precondition(choice.mode == .create && choice.destination == nil)
        choice.select("/Volumes/Disk A")
        precondition(choice.destination == .create(parent: "/Volumes/Disk A", name: "Owner"))
        choice.name = "  "
        precondition(choice.destination == nil)
        choice.mode = .existing
        precondition(choice.selectedPath == nil && choice.destination == nil)
        for path in ["/Volumes/Disk A/Owner", "/数据/%20 #1/目录 ", #"D:\Data\Owner"#, #"\\server\share\用户"#] {
            choice.select(path)
            precondition(choice.destination == .existing(root: path))
        }
        choice.name = "changed"
        precondition(choice.destination == .existing(root: #"\\server\share\用户"#))
        choice.mode = .create
        precondition(choice.destination == nil && choice.selectedPath == nil)
        choice.select("")
        precondition(choice.destination == nil)
        choice.name = "  A B  "
        choice.select("/Volumes/Disk #1/目录 ")
        precondition(choice.destination == .create(parent: "/Volumes/Disk #1/目录 ", name: "  A B  "))
        choice.mode = .create
        precondition(choice.selectedPath == "/Volumes/Disk #1/目录 ")
        choice.mode = .existing
        precondition(choice.destination == nil)
        choice.select("/")
        precondition(choice.destination == .existing(root: "/"))
        print("IOS-FN-08 personal folder checks passed")
    }
}
