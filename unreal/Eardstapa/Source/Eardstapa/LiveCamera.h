#pragma once

#include <atomic>

#include "CoreMinimal.h"
#include "GameFramework/Actor.h"
#include "Optics.h"
#include "Seat.h"
#include "LiveCamera.generated.h"

class ACockpit;
class APlace;
class UMaterialInstanceDynamic;
class UMaterialInterface;
class AVehicle;
class FRHIGPUTextureReadback;
class USceneCaptureComponent2D;
class UTextureRenderTarget2D;

/**
 * The picture from a drone that is flown by hand, some 20 times a second, or a small one from a wingman, 5 times.
 *
 * Nothing here waits for the graphics card: a picture is drawn with one frame, copied with the next, fetched when the
 * copy is there and made into a JPEG on another thread. A picture that HARIS isn't ready for is skipped.
 */
UCLASS()
class ALiveCamera : public AActor
{
	GENERATED_BODY()

public:
	ALiveCamera();
	virtual void EndPlay(const EEndPlayReason::Type Reason) override;

	/** What HARIS asks for. */
	void Want(EView InView, const FSeat::FTurn& InTurn, int32 Width, int32 Height);

	/** How light the picture is, in stops: as the scans. Dark is how dark it is outside, from 0 to 1. */
	void Expose(float Bias, double InDark);

	/** What kind of camera it is. Sensor draws its faults; without it there are none. */
	void Fit(const FOptics& InOptics, UMaterialInterface* Sensor);

	/** After Fit. The picture that a thermal camera would give, drawn over the other one; nullptr for the ordinary picture.
	    Dry takes the place of the rain in it: drops are as warm as the air. */
	void Heat(UMaterialInterface* Picture, UMaterialInterface* Dry);
	void Be(EStyle InStyle);
	bool IsThermal() const;
	bool IsSmall() const;

	/** When its next picture is due, in seconds of real time. */
	double Due() const { return Next; }

	/** Every frame, after the vehicle has moved. bFrameTaken is whether another camera draws its picture with this frame, as one
	    is enough. Send gets the body of the request, and must be followed by Sent. */
	void Work(const AVehicle* Vehicle, const TMap<FString, TObjectPtr<AVehicle>>& All, const APlace& Place, bool& bFrameTaken, TFunctionRef<void(const FString& Body)> Send);
	void Sent(bool bTaken);

private:
	/** Shared with the render thread and the one that makes the JPEG, which may finish after this camera has gone. */
	struct FDesk
	{
		struct FTray
		{
			TUniquePtr<FRHIGPUTextureReadback> Copy; // render thread only
			FString From;                            // where the picture was taken from; not touched while it is busy
			std::atomic<bool> bBusy = false;         // from asking for the copy until the picture is fetched
		};
		FTray Trays[3];                              // a copy takes a few frames, so several are on their way
		FCriticalSection Lock;
		FString Body;                                // the newest picture, ready to send
		std::atomic<float> Light = -1;               // of the newest picture, from 0 to 1
	};

	void Copy();
	void Fetch();

	UPROPERTY()
	TObjectPtr<USceneCaptureComponent2D> Lens;
	UPROPERTY()
	TObjectPtr<UTextureRenderTarget2D> Film;

	TSharedPtr<FDesk, ESPMode::ThreadSafe> Desk;
	FString From;          // where the last picture was drawn from, and the vehicles in it, as JSON fields
	UPROPERTY()
	TObjectPtr<UMaterialInstanceDynamic> Sensor;
	FOptics Optics;
	EStyle Style = EStyle::Ordinary;
	EView View = EView::Nose;
	FSeat Seat;
	UPROPERTY()
	TObjectPtr<ACockpit> Cockpit; // while it is in one
	bool bThermal = false;
	float Bias = 0;        // stops, for the time of day
	double Opened = 0;     // and what the camera adds of itself
	double Dark = 0;
	double Drew = 0;       // when the last picture was drawn
	FSeat::FTurn Turn;
	double Next = 0;       // when to draw the next picture, in seconds of real time
	bool bDrawn = false;   // drawn with the last frame, to be copied with this one
	bool bSending = false;
	int32 Taken = 0;
	double Began = 0;
};
