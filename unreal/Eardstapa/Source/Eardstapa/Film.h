#pragma once

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Film.generated.h"

class FFrameGrabber;

/**
 * Writes what is in the window as numbered pictures, 30 for each second of real time, as HARIS goes on in real time too.
 * Command line: -Film=<folder>. The number of a picture is the thirtieth of a second it was taken in, so if the window
 * was held up (by a scan), some numbers are missing: show the one before for longer.
 */
UCLASS()
class AFilm : public AActor
{
	GENERATED_BODY()

public:
	AFilm();
	virtual void BeginPlay() override;
	virtual void Tick(float DeltaSeconds) override;
	virtual void EndPlay(const EEndPlayReason::Type Reason) override;

private:
	void Save();

	FString Folder;
	TSharedPtr<FFrameGrabber> Grabber;
	double Began = 0;
	int32 Last = -1;
};
