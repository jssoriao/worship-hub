import SwiftUI
import WorshipHubKit
/// The songs kept on this device (never removed automatically), apart from what was downloaded for churches.
struct DeviceStorageSection: View {
  let rows: [AppModel.DeviceRow]
  @Binding var deleting: Song?
  @Binding var deletingBroken: DeviceID?
  var body: some View {
    Section {
      if rows.isEmpty {
        Text("Nothing saved").foregroundStyle(Theme.mutedForeground).themedRow()
      } else {
        ForEach(rows) { row in
          VStack(alignment: .leading, spacing: 2) {
            HStack {
              Text(row.title).lineLimit(1)
              Spacer()
              Text(row.bytes.sizeText).font(.subheadline.monospacedDigit()).foregroundStyle(Theme.mutedForeground)
              Menu {
                Button("Delete…", systemImage: "trash", role: .destructive) {
                  if let song = row.song { deleting = song } else if let id = row.broken { deletingBroken = id }
                }
              } label: {
                Image(systemName: "ellipsis.circle").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
              }
              .accessibilityLabel("More for \(row.title)")
            }
            Text(row.detail).font(.caption).foregroundStyle(Theme.mutedForeground)
          }
          .themedRow()
          .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button("Delete", role: .destructive) {
              if let song = row.song { deleting = song } else if let id = row.broken { deletingBroken = id }
            }
          }
        }
      }
    } header: {
      StorageHeader(title: "On This Device", systemImage: "iphone", total: rows.isEmpty ? nil : rows.reduce(0) { $0 + $1.bytes })
    } footer: {
      Text("Songs on this device are never removed automatically.")
    }
  }
}

/// A Storage section's title: the shared list title, with its icon and the section's size.
struct StorageHeader: View {
  let title: String
  let systemImage: String
  var total: Int64? = nil
  var body: some View { ListHeader(title: title, systemImage: systemImage, value: total?.sizeText) }
}
