import SwiftUI

// Only this small view observes the page-by-page PhotoKit counter.
struct PreparingPhotos: View {
    @ObservedObject var meter: PhotoPreparation
    let cancel: () -> Void
    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 8) {
                ProgressView().controlSize(.small).tint(Color.pine)
                Text(meter.cancelling ? L("正在取消", "Cancelling") :
                        meter.read == meter.total ? L("正在保存队列", "Saving queue") :
                        L("正在准备照片", "Preparing photos")).font(.subheadline.weight(.semibold))
                Spacer(minLength: 0)
                Button(L("取消", "Cancel"), action: cancel)
                    .font(.subheadline).buttonStyle(.borderless).disabled(meter.cancelling)
                    .accessibilityIdentifier("cancelPhotoPreparation")
            }
            ProgressView(value: Double(meter.read), total: Double(max(1, meter.total))).tint(Color.pine)
            HStack {
                Text(L("可切换页面，准备好后自动备份", "You can browse while we prepare."))
                    .lineLimit(2).layoutPriority(-1)
                Spacer(minLength: 4)
                Text("\(meter.read) / \(meter.total)").monospacedDigit()
            }.font(.caption).foregroundStyle(.secondary)
        }
        .accessibilityIdentifier("photoPreparation")
    }
}

struct PhotoBackupStatus: View {
    @ObservedObject var backup: Backup
    let open: () -> Void

    private var title: String {
        if backup.running {
            if backup.book.paused { return L("正在暂停", "Pausing") }
            if backup.connecting { return L("正在核对云端记录", "Checking cloud copies") }
            return L("正在备份", "Backing up")
        }
        if backup.failure != nil { return L("备份未完成", "Backup incomplete") }
        if !backup.pending.isEmpty {
            return backup.book.paused ? L("备份已暂停", "Backup paused") : L("等待备份", "Ready to back up")
        }
        return L("备份完成", "Backup complete")
    }

    var body: some View {
        Group {
            if let meter = backup.preparation {
                PreparingPhotos(meter: meter, cancel: backup.cancelPreparation)
            } else if backup.running || !backup.pending.isEmpty || backup.failure != nil || backup.finishedCount > 0 {
                Button(action: open) {
                    VStack(alignment: .leading, spacing: 7) {
                        HStack(spacing: 8) {
                            if backup.connecting { ProgressView().controlSize(.small).tint(Color.pine) }
                            else {
                                Image(systemName: backup.failure != nil ? "exclamationmark.circle" :
                                        backup.running ? "icloud.and.arrow.up" :
                                        backup.pending.isEmpty ? "checkmark.icloud" : "pause.circle")
                                    .foregroundStyle(Color.pine)
                            }
                            Text(title).font(.subheadline.weight(.semibold))
                            Spacer(minLength: 4)
                            if backup.running {
                                Text("\(backup.processed) / \(backup.processed + backup.pending.count)")
                            } else if !backup.pending.isEmpty {
                                Text("\(backup.pending.count)" + L(" 项待处理", " pending"))
                            } else if backup.finishedCount > 0 {
                                Text("\(backup.finishedCount)" + L(" 项", " files"))
                            }
                            Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
                        }.font(.subheadline.monospacedDigit())
                        if backup.running {
                            ProgressView(value: backup.overallProgress).tint(Color.pine)
                            Text(backup.connecting ? L("查看备份队列", "View backup queue") :
                                 [backup.transferLabel, backup.rate].filter { !$0.isEmpty }.joined(separator: "  ·  "))
                                .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                        } else if let failure = backup.failure {
                            Text(failure).lineLimit(2).font(.caption).foregroundStyle(.secondary)
                        }
                    }.contentShape(Rectangle())
                }.buttonStyle(Touch()).accessibilityIdentifier("openPhotoBackupQueue")
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).stroke(.white.opacity(0.65)))
        .shadow(color: .ink.opacity(0.10), radius: 12, y: 5)
        .frame(maxWidth: 440).padding(.horizontal, 16)
    }
}
